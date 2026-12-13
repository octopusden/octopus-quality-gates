package org.octopusden.octopus.quality

import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ProviderFactory
import org.gradle.api.provider.SetProperty
import org.octopusden.octopus.quality.internal.defaultFamilies
import javax.inject.Inject

open class OctopusQualityExtension
    @Inject
    constructor(
        objects: ObjectFactory,
    ) {
        val coverage: CoverageExtension = objects.newInstance(CoverageExtension::class.java)
        val familyVersions: FamilyVersionsExtension = objects.newInstance(FamilyVersionsExtension::class.java)
        val publication: PublicationExtension = objects.newInstance(PublicationExtension::class.java)
        val kotlin: KotlinExtension = objects.newInstance(KotlinExtension::class.java)
        val java: JavaExtension = objects.newInstance(JavaExtension::class.java)
        val groovy: GroovyExtension = objects.newInstance(GroovyExtension::class.java)

        /**
         * Subprojects to exclude from coverage verification (qualityCoverage), by project path,
         * e.g. `":a:core"`; only that project is excluded.
         *
         * A bare name (e.g. `"core"`) still matches every project with that name, but is deprecated:
         * it logs a warning naming each project it matched. An entry that matches no project also warns.
         */
        val coverageExcludedProjects: SetProperty<String> = objects.setProperty(String::class.java).convention(emptySet())

        /**
         * Task names to exclude from the aggregate quality-gate task dependencies.
         *
         * Applies ONLY to the `qualityStatic` / `qualityCoverage` aggregate tasks (and, transitively,
         * `qualityCheck`) — it prunes which analysis/coverage tasks those aggregates depend on.
         * It does NOT touch the standard `check` → `test` task graph: an excluded `test` still runs
         * under `check`, it is simply not pulled in by `qualityCoverage`.
         *
         * Excluding a module's `test` also drops that module's coverage report and verification from
         * `qualityCoverage` (they depend on `test`), with a warning that its coverage floor is not
         * enforced there.
         *
         * While at least one module's `test` is excluded this way, the root project's merged (or own)
         * Kover report and verification are not wired into `qualityCoverage` either, since the merge
         * depends on every module's `test`; a warning names the excluded tasks. Per-module coverage of
         * the remaining modules stays wired.
         *
         * Limitation: only the standard `test` task is handled. Kover's per-module coverage tasks also
         * depend on every other Test task of the module (e.g. `integrationTest`), so excluding those
         * still runs them.
         */
        val excludedTasks: SetProperty<String> = objects.setProperty(String::class.java).convention(emptySet())

        fun coverage(action: Action<CoverageExtension>) = action.execute(coverage)

        fun familyVersions(action: Action<FamilyVersionsExtension>) = action.execute(familyVersions)

        fun publication(action: Action<PublicationExtension>) = action.execute(publication)

        fun kotlin(action: Action<KotlinExtension>) = action.execute(kotlin)

        fun java(action: Action<JavaExtension>) = action.execute(java)

        fun groovy(action: Action<GroovyExtension>) = action.execute(groovy)

        fun excludeTasks(vararg tasks: String) {
            excludedTasks.addAll(*tasks)
        }

        /** Excludes projects from coverage; see [coverageExcludedProjects] for the path and bare-name forms. */
        fun excludeProjects(vararg projects: String) {
            coverageExcludedProjects.addAll(*projects)
        }
    }

open class FamilyVersionsExtension
    @Inject
    constructor(
        objects: ObjectFactory,
        providers: ProviderFactory,
    ) {
        /**
         * Runs the family gate (report-only unless [failOnViolation]); false switches the gate and alignment off
         * for the whole build, with one warning. Defaults to the Gradle property [ENABLED_PROPERTY]
         * (`-P`, `gradle.properties` or `ORG_GRADLE_PROJECT_`), else true; a value set here wins over the property.
         * The property is read, and a value other than `true` or `false` fails the build, only when the build
         * script does not set this.
         */
        val enabled =
            objects.property(Boolean::class.java).convention(
                providers
                    .gradleProperty(ENABLED_PROPERTY)
                    .map {
                        // Only reached when the build script did not set enabled: the warning names the property then.
                        enabledFromProperty = true
                        it.toBooleanStrictOrNull()
                            ?: throw GradleException("Gradle property $ENABLED_PROPERTY must be 'true' or 'false', got '$it'")
                    }.orElse(true),
            )

        /** True once [enabled] has taken its value from the Gradle property rather than the build script. */
        internal var enabledFromProperty = false
            private set

        /** Puts each family's modules on a virtual platform, so dependency resolution selects one version per family. */
        val align = objects.property(Boolean::class.java).convention(false)

        /** Fails `verifyFamilyVersions` (and `check`) on a mixed family; by default it only warns. */
        val failOnViolation = objects.property(Boolean::class.java).convention(false)

        /** Also verifies `testRuntimeClasspath`, as a classpath of its own. */
        val includeTests = objects.property(Boolean::class.java).convention(false)

        /** Family key to a full-match regex for `group:module`. Use put to add or replace a rule. */
        val families = objects.mapProperty(String::class.java, String::class.java).apply { set(defaultFamilies) }

        /** Projects, by path (e.g. `":legacy"`), left out of both alignment and verification. */
        val excludedProjects = objects.setProperty(String::class.java)

        fun excludeProjects(vararg paths: String) {
            excludedProjects.addAll(*paths)
        }

        companion object {
            /** Gradle property that sets the default of [enabled] for the whole build. */
            const val ENABLED_PROPERTY = "octopusQuality.familyVersions.enabled"
        }
    }

open class CoverageExtension
    @Inject
    constructor(
        objects: ObjectFactory,
    ) {
        enum class Tool { AUTO, JACOCO, KOVER }

        /**
         * Enable coverage. Governs BOTH the coverage report and verification on `check`/`build`:
         * when `false`, neither the report nor the verify task runs on `check` and no coverage rule is
         * configured (for Kover and JaCoCo alike); when `true` (default) the report runs on `check` while
         * floor enforcement is gated by [verifyInCheck] (or the `qualityCoverage` aggregate).
         * Set to `false` for repos without tests.
         */
        val enabled = objects.property(Boolean::class.java).convention(true)

        /**
         * Enforce the per-module line-coverage floor on `check`/`build`.
         *
         * Default `false`: with coverage `enabled` (the default) the report still runs on `check`,
         * but the floor is NOT enforced there — enforce it via the `qualityCoverage` aggregate task.
         * Set to `true` to additionally gate `check` on `koverVerify` / `jacocoTestCoverageVerification`.
         * Has no effect when `enabled` is `false` (no report and no verify run on `check`).
         */
        val verifyInCheck = objects.property(Boolean::class.java).convention(false)

        /** Coverage tool selection. AUTO detects based on project languages. */
        val tool = objects.property(Tool::class.java).convention(Tool.AUTO)

        /**
         * Names of ADDITIONAL `Test` tasks whose coverage the aggregated JaCoCo report counts,
         * beyond the standard `test`. Empty by default.
         *
         * Names are matched unqualified, so one entry covers that task in every module that
         * defines it. [OctopusQualityExtension.excludedTasks] wins over a declaration here.
         *
         * The rationale for making this opt-in is on `isCoverageSuite` in `internal/TaskSelection`.
         *
         * ```
         * coverage { additionalTestTasks.add("unitTest") }
         * excludeTasks(":teamcity-client:test")   // docker-bound; `unitTest` still counts
         * ```
         */
        val additionalTestTasks: SetProperty<String> =
            objects.setProperty(String::class.java).convention(emptySet())

        /** Minimum line coverage per module (default 10%). */
        val minimumLineCoverage =
            objects
                .property(java.math.BigDecimal::class.java)
                .convention(java.math.BigDecimal("0.10"))

        /** Minimum overall aggregated line coverage (default 70%). */
        val overallMinimum =
            objects
                .property(java.math.BigDecimal::class.java)
                .convention(java.math.BigDecimal("0.70"))
    }

open class PublicationExtension
    @Inject
    constructor(
        objects: ObjectFactory,
    ) {
        /**
         * Enforce Maven Central readiness (`validatePublications` wired into `check`) for every
         * `maven-publish` project. Set to false for repos that are not published to Maven Central,
         * so `check` does not require sources/javadoc JARs and full POM metadata.
         *
         * Root-level / per-repo / all-or-nothing by design.
         */
        val validateForMavenCentral = objects.property(Boolean::class.java).convention(true)

        /**
         * The exact set of Maven publications this build is expected to declare.
         *
         * Setting this does NOT switch the check on by itself — [enforceCentralPublications] does.
         * Declaring the set without the flag leaves `verifyCentralPublicationPolicy` skipped.
         *
         * An EMPTY set is a meaningful value: "this build must declare no publications", which is
         * what a deployable wants. Once enforcement is on, the task is wired into `check`, so drift
         * is caught in review rather than at the next release.
         *
         * Note what this does and does not know. It compares the publications the build DECLARES,
         * not the ones a given repository would receive: it does not inspect publishing
         * repositories, so a publication aimed only at an internal Artifactory counts here too.
         * Deciding what may actually reach Maven Central is the release pipeline's job, via
         * `fat-jar-publication-allowlist`. This check exists to make the declared set stable.
         *
         * Each entry identifies one publication as
         * `projectPath|publicationName|groupId:artifactId|[sorted extension:classifier]`, for example
         * `":client|maven|org.example:client|[jar, jar:javadoc, jar:sources]"`.
         *
         * The composite shape is not decoration. A project path alone cannot distinguish two
         * publications in the same project, and is constant in a single-module build; without the
         * coordinate an overridden artifactId or a plugin marker under a different group goes
         * unnoticed; without the artifact signatures, attaching another classifier to an existing
         * publication changes nothing. The version is excluded on purpose — every release changes it.
         *
         * The easiest way to obtain the values is to enable enforcement with an empty set once and
         * run the task: the failure message prints the actual set, which can be pasted back.
         */
        val centralPublications: SetProperty<String> =
            objects.setProperty(String::class.java).convention(emptySet())

        /**
         * Turn the publication-set check on. Off by default, so bumping the plugin never starts
         * failing a repository that has not opted in.
         *
         * This is a separate switch rather than "enforce when the set is non-empty", because an
         * EMPTY set is itself a meaningful declaration — "this repository must publish nothing" —
         * and that is exactly the case worth guarding in a deployable. Gradle gives collection
         * properties an empty-collection convention, so an unset property and a deliberately empty
         * one are indistinguishable without this flag.
         */
        val enforceCentralPublications = objects.property(Boolean::class.java).convention(false)
    }

open class KotlinExtension
    @Inject
    constructor(
        objects: ObjectFactory,
    ) {
        /** Whether Kotlin tools (detekt, ktlint) fail the build on violations. */
        val failOnViolation = objects.property(Boolean::class.java).convention(false)
    }

open class JavaExtension
    @Inject
    constructor(
        objects: ObjectFactory,
    ) {
        /** Whether Java tools (checkstyle, pmd, spotbugs, errorprone) fail the build on violations. */
        val failOnViolation = objects.property(Boolean::class.java).convention(false)

        /**
         * Run ErrorProne on every module that has Java source. Off by default, so bumping the
         * plugin never starts failing a repository that has not opted in — and because the pinned
         * engine needs a build JVM of at least 11, which the repos still building on 8 do not meet.
         *
         * Only ErrorProne's on-by-default ERROR checks run; its warnings are suppressed, because
         * that ERROR set is the part designed to flag things that are always a bug. Whether a
         * finding stops the build is governed by [failOnViolation], like every other Java analyser
         * here — with ONE exception this switch cannot reach: ErrorProne demotes an ERROR check
         * only when the check declares `disableable = true`, so the small non-disableable set
         * (e.g. `UnicodeDirectionalityCharacters`) still fails the compile even with
         * [failOnViolation] off. Suppress those at the call site if one ever fires.
         */
        val errorProne = objects.property(Boolean::class.java).convention(false)

        /**
         * ErrorProne analysis engine version, when the pinned default does not fit.
         *
         * The engine is coupled to javac internals, so each release supports a bounded JDK range
         * and CRASHES outside it — `NoSuchFieldError` out of `ASTHelpers`, a javac-plugin failure
         * that [failOnViolation] cannot downgrade because it is not a finding. The default is
         * pinned low enough to stay usable on this plugin's documented JDK floor; a repository
         * building on a newer JDK than the default supports raises it here rather than losing the
         * gate. See the engine/JDK table in `docs/Octopus Quality Plugin CI Reference.md`.
         */
        val errorProneVersion =
            objects
                .property(String::class.java)
                .convention(org.octopusden.octopus.quality.internal.BuildConstants.ERRORPRONE_VERSION)
    }

open class GroovyExtension
    @Inject
    constructor(
        objects: ObjectFactory,
    ) {
        /** Whether Groovy tools (codenarc) fail the build on violations. */
        val failOnViolation = objects.property(Boolean::class.java).convention(false)
    }
