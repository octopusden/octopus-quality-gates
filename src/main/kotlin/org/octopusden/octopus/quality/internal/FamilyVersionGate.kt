package org.octopusden.octopus.quality.internal

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentSelector
import org.gradle.api.artifacts.result.ResolvedVariantResult
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.gradle.api.attributes.Category
import org.gradle.api.logging.Logger
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.octopusden.octopus.quality.FamilyVersionsExtension.Companion.ENABLED_PROPERTY
import org.octopusden.octopus.quality.OctopusQualityExtension
import java.util.concurrent.atomic.AtomicBoolean

internal object FamilyVersionGate {
    private const val TASK_NAME = "verifyFamilyVersions"

    /** Logs the "disabled" warning once per build, from whichever gate is skipped first. */
    internal abstract class OffWarning : BuildService<BuildServiceParameters.None> {
        private val done = AtomicBoolean()

        fun warn(
            logger: Logger,
            message: String,
        ) {
            if (done.compareAndSet(false, true)) logger.warn(message)
        }
    }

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
                // A stale property on a build agent must not switch the gate off silently. Gradle cannot tell whether the
                // build script set enabled, so with the property at false both sources are named. Exact match, as the
                // strict parser takes only "false".
                val how =
                    if (root.providers.gradleProperty(ENABLED_PROPERTY).orNull == "false") {
                        "in the build script (familyVersions.enabled) or by Gradle property $ENABLED_PROPERTY=false " +
                            "(-P, gradle.properties or ORG_GRADLE_PROJECT_)"
                    } else {
                        "in the build script (familyVersions.enabled)"
                    }
                val message = "octopusQuality: Family version check and alignment are disabled $how"
                // Warned by the first gate skipped, not here: a configuration cache hit does not run this block, and
                // the root gate is not always in the task graph (a root without a check task, `:app:check`).
                val once = root.gradle.sharedServices.registerIfAbsent("octopusQualityFamilyOffWarning", OffWarning::class.java) {}
                gates.values.forEach { gate ->
                    gate.configure {
                        it.usesService(once)
                        it.onlyIf("family versions disabled") { task ->
                            once.get().warn(task.logger, message)
                            false
                        }
                    }
                }
                return@afterEvaluate
            }
            val families = options.families.get()
            validateFamilies(families)
            val excluded = options.excludedProjects.get()
            (excluded - gates.keys.map { it.path }.toSet()).forEach {
                val hint = if (it.startsWith(":")) "" else "; give the full path, e.g. ':$it'"
                root.logger.warn("octopusQuality.familyVersions.excludeProjects: '$it' matches no project path$hint")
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
        val result = configuration.incoming.resolutionResult
        // Gradle snapshots the provider's string values for the configuration cache.
        // A report-only gate must not turn a green check red; failOnViolation makes these failures.
        // Up to Gradle 8.13 a failed graph throws; from 8.14 on its modules come back unresolved and their subtrees
        // are missing, which can hide a split. Either way the classpath is not checked.
        val (modules, unresolved) =
            try {
                result.allComponents
                    .filter { it.variants.none(::isPlatform) }
                    .mapNotNull { it.id as? ModuleComponentIdentifier }
                    .associate { "${it.group}:${it.module}" to it.version } to
                    result.allDependencies.filterIsInstance<UnresolvedDependencyResult>()
            } catch (e: GradleException) {
                return notChecked(project, listOf("Family versions not checked on $path: ${reason(e)}"))
            }
        val failures =
            unresolved
                .map { dependency ->
                    val selector = dependency.attempted
                    val module = (selector as? ModuleComponentSelector)?.let { "${it.group}:${it.module}" } ?: selector.displayName
                    module to dependency.failure
                }.distinctBy { it.first }
                .map { (module, failure) -> "Family versions not checked on $path: $module did not resolve: ${reason(failure)}" }
        return notChecked(project, failures) + familyFindings(modules, families, path, aligned)
    }

    /**
     * A project with no JVM sources and no repositories of its own (a root that applies `java` only to share
     * conventions) has no classpath worth checking: its failure is logged at info, not reported. A sourceless
     * project that declares a repository (a packaging module) still ships a classpath and is reported.
     */
    private fun notChecked(
        project: Project,
        messages: List<String>,
    ): List<String> {
        // "Sources" as LanguageDetector defines them: files under src/<sourceSet>/{kotlin,java,groovy}.
        // A module with only generated sources (e.g. under build/) counts as sourceless.
        // Repositories declared only in settings leave project.repositories empty, so such a project is skipped too.
        if (messages.isEmpty() || LanguageDetector.hasAnySource(project) || project.repositories.isNotEmpty()) return messages
        messages.forEach {
            project.logger.info("${project.displayName} has no JVM sources and no repositories, so this is not reported: $it")
        }
        return emptyList()
    }

    private fun reason(failure: Throwable) =
        generateSequence(failure) { it.cause }
            .mapNotNull { it.message?.trimEnd('.') }
            .distinct()
            .joinToString(": ")

    private fun isPlatform(variant: ResolvedVariantResult): Boolean {
        // Resolution results carry desugared (String) attribute values, so the typed Category key does not match.
        val key = variant.attributes.keySet().firstOrNull { it.name == Category.CATEGORY_ATTRIBUTE.name }
        val category = key?.let { variant.attributes.getAttribute(it)?.toString() }
        return category == Category.REGULAR_PLATFORM || category == Category.ENFORCED_PLATFORM
    }
}
