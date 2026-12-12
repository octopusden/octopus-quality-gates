package org.octopusden.octopus.quality.internal

import org.gradle.api.GradleException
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
        // Applied again in a subproject: the gates of the enclosing build already cover it.
        if (TASK_NAME in root.tasks.names) return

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
            if (!options.enabled.get()) {
                gates.values.forEach { gate -> gate.configure { it.setEnabled(false) } }
                return@afterEvaluate
            }
            val families = options.families.get()
            validateFamilies(families)
            val excluded = options.excludedProjects.get()
            (excluded - gates.keys.map { it.path }.toSet()).forEach {
                root.logger.warn(
                    "octopusQuality.familyVersions.excludeProjects: '$it' matches no project path; give the full path, e.g. ':$it'",
                )
            }
            val aligned = options.align.get() && families.isNotEmpty()
            gates.forEach { (project, gate) ->
                if (project.path in excluded) {
                    gate.configure { it.setEnabled(false) }
                    return@forEach
                }
                if (aligned) {
                    project.dependencies.components.all(FamilyAlignmentRule::class.java) {
                        it.params(LinkedHashMap(families))
                    }
                }
                val classpaths = listOfNotNull("runtimeClasspath", "testRuntimeClasspath".takeIf { options.includeTests.get() })
                gate.configure { task ->
                    // Looked up when the findings are read, not here: a task realized early (subprojects { tasks.all {} })
                    // runs this action before the subproject has applied the plugin that creates its classpaths.
                    task.findings.addAll(project.provider { classpaths.flatMap { findings(project, families, it, aligned) } })
                }
            }
        }
    }

    private fun findings(
        project: Project,
        families: Map<String, String>,
        name: String,
        aligned: Boolean,
    ): List<String> {
        val configuration = project.configurations.findByName(name) ?: return emptyList()
        if (!configuration.isCanBeResolved) return emptyList()
        val path = project.absoluteProjectPath(name)
        // Gradle snapshots the provider's string values for the configuration cache.
        val modules =
            try {
                configuration.incoming.resolutionResult.allComponents
                    .filter { it.variants.none(::isPlatform) }
                    .mapNotNull { it.id as? ModuleComponentIdentifier }
                    .associate { "${it.group}:${it.module}" to it.version }
            } catch (e: GradleException) {
                // A report-only gate must not turn a green check red; failOnViolation makes this a failure.
                return listOf("Family versions not checked on $path: ${e.message}")
            }
        return familyFindings(modules, families, path, aligned)
    }

    private fun isPlatform(variant: ResolvedVariantResult): Boolean {
        // Resolution results carry desugared (String) attribute values, so the typed Category key does not match.
        val key = variant.attributes.keySet().firstOrNull { it.name == Category.CATEGORY_ATTRIBUTE.name }
        val category = key?.let { variant.attributes.getAttribute(it)?.toString() }
        return category == Category.REGULAR_PLATFORM || category == Category.ENFORCED_PLATFORM
    }
}
