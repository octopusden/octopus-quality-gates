package org.octopusden.octopus.quality.internal

import org.gradle.api.Project
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedVariantResult
import org.gradle.api.attributes.Category
import org.octopusden.octopus.quality.OctopusQualityExtension

internal object FamilyVersionGate {
    private const val TASK_NAME = "verifyFamilyVersions"

    fun register(
        root: Project,
        extension: OctopusQualityExtension,
    ) {
        val gates =
            root.allprojects.associateWith { project ->
                val gate =
                    project.tasks.register(TASK_NAME, FamilyVersionCheck::class.java) {
                        it.findings.convention(emptyList())
                        it.failOnViolation.set(extension.familyVersions.failOnViolation)
                        it.group = "verification"
                        it.description = "Checks resolved runtime classpaths for mixed library family versions."
                    }
                project.tasks.matching { it.name == "check" }.configureEach { it.dependsOn(gate) }
                gate
            }
        gates.getValue(root).configure { it.dependsOn(gates.filterKeys { project -> project != root }.values) }

        // Read the root DSL once, before subproject scripts start resolving dependencies.
        root.afterEvaluate {
            val options = extension.familyVersions
            val families = options.families.get()
            val excluded = extension.coverageExcludedProjects.get()
            gates.forEach { (project, gate) ->
                if (isProjectExcluded(project.path, project.name, excluded)) {
                    gate.configure { it.setEnabled(false) }
                } else {
                    if (options.align.get() && families.isNotEmpty()) {
                        project.dependencies.components.all(FamilyAlignmentRule::class.java) {
                            it.params(LinkedHashMap(families))
                        }
                    }
                    gate.configure { task ->
                        addFindings(task, project, families, "runtimeClasspath")
                        if (options.includeTests.get()) {
                            addFindings(task, project, families, "testRuntimeClasspath")
                        }
                    }
                }
            }
        }
    }

    private fun addFindings(
        task: FamilyVersionCheck,
        project: Project,
        families: Map<String, String>,
        name: String,
    ) {
        val configuration = project.configurations.findByName(name) ?: return
        if (!configuration.isCanBeResolved) return

        val path = project.absoluteProjectPath(name)
        val resolution = configuration.incoming.resolutionResult
        // Gradle snapshots the provider's string values for the configuration cache.
        task.findings.addAll(
            project.provider {
                val modules =
                    resolution.allComponents
                        .filter { it.variants.any { variant -> !isPlatform(variant) } }
                        .mapNotNull { it.id as? ModuleComponentIdentifier }
                        .associate { "${it.group}:${it.module}" to it.version }
                familyFindings(modules, families, path)
            },
        )
    }

    private fun isPlatform(variant: ResolvedVariantResult): Boolean {
        // Resolution results carry desugared (String) attribute values, so the typed Category key does not match.
        val key = variant.attributes.keySet().firstOrNull { it.name == Category.CATEGORY_ATTRIBUTE.name }
        val category = key?.let { variant.attributes.getAttribute(it)?.toString() }
        return category == Category.REGULAR_PLATFORM || category == Category.ENFORCED_PLATFORM
    }
}
