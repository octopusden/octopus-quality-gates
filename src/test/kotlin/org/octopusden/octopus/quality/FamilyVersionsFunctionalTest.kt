package org.octopusden.octopus.quality

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.jar.JarOutputStream

private const val ENABLED = "octopusQuality.familyVersions.enabled"

class FamilyVersionsFunctionalTest {
    @TempDir
    lateinit var dir: File

    /** The pre-3.5 defaults, for tests of the report-only and unaligned paths. */
    private val reportOnly = "familyVersions { align.set(false); failOnViolation.set(false) }"
    private val unaligned = "familyVersions { align.set(false) }"

    private val split =
        """
        implementation("io.netty:netty-codec-http:4.2.22")
        implementation("example.lib:client:1")
        """.trimIndent()

    @Test
    fun `check warns with selected modules and insight commands and reuses configuration cache`() {
        fixture(split, reportOnly)
        assertSplit(runner().build())
        val again = runner().build()
        assertTrue("Reusing configuration cache" in again.output, again.output)
        assertEquals(TaskOutcome.SUCCESS, again.task(":verifyFamilyVersions")?.outcome, again.output)
        assertEquals(TaskOutcome.SUCCESS, again.task(":app:verifyFamilyVersions")?.outcome, again.output)
        assertSplit(again)
    }

    @Test
    fun `enforcement, on by default, fails check on a transitive split`() {
        fixture(split, unaligned)
        val result = runner().buildAndFail()
        assertEquals(TaskOutcome.FAILED, result.task(":app:verifyFamilyVersions")?.outcome, result.output)
        assertSplit(result)
        val again = runner().buildAndFail()
        assertTrue("Reusing configuration cache" in again.output, again.output)
        assertEquals(TaskOutcome.FAILED, again.task(":app:verifyFamilyVersions")?.outcome, again.output)
        assertSplit(again)
    }

    @Test
    fun `a platform aligns the selected versions`() {
        module("io.netty:netty-bom:4.2.22.1", "io.netty:netty-common:4.2.22", platform = true)
        fixture(split + "\nimplementation(platform(\"io.netty:netty-bom:4.2.22.1\"))", unaligned)
        assertClean(runner().build())
    }

    @Test
    fun `by default alignment upgrades the transitive dependency and survives cache reuse`() {
        fixture(split)
        val first = runner().build()
        assertClean(first)
        assertTrue("netty-common-4.2.22.jar" in first.output, first.output)
        val again = runner().build()
        assertClean(again)
        assertTrue("Reusing configuration cache" in again.output, again.output)
        assertTrue("netty-common-4.2.22.jar" in again.output, again.output)
    }

    @Test
    fun `aligning one family leaves another family's version alone`() {
        // jackson-core exists at the version Netty aligns to; only a shared platform would pull it there.
        module("com.fasterxml.jackson.core:jackson-core:2.18")
        module("com.fasterxml.jackson.core:jackson-core:4.2.22")
        fixture(split + "\nimplementation(\"com.fasterxml.jackson.core:jackson-core:2.18\")", "familyVersions { align.set(true) }")
        val result = runner().build()
        assertClean(result)
        assertTrue("netty-common-4.2.22.jar" in result.output && "jackson-core-2.18.jar" in result.output, result.output)
    }

    @Test
    fun `coverage exclusions do not switch the family gate off`() {
        fixture(split, "$reportOnly\nexcludeProjects(\":app\")")
        assertSplit(runner().build())
    }

    @Test
    fun `tasks realized early by the root script still see the classpath`() {
        fixture(split, unaligned, "subprojects { tasks.all { } }")
        val result = runner().buildAndFail()
        assertEquals(TaskOutcome.FAILED, result.task(":app:verifyFamilyVersions")?.outcome, result.output)
        assertSplit(result)
    }

    @Test
    fun `the plugin applied in a subproject as well keeps one gate per project`() {
        fixture(split, reportOnly, appPlugins = "java\n    id(\"org.octopusden.octopus-quality\")")
        assertSplit(runner().build())
    }

    @Test
    fun `a family BOM is neither aligned nor counted with alignment on`() {
        // The BOM's own version is not a member version: on the platform it would drag netty-common to 4.2.30.
        module("io.netty:netty-common:4.2.30")
        module("io.netty:netty-bom:4.2.30", "io.netty:netty-common:4.2.22", platform = true)
        fixture(
            split + "\nimplementation(platform(\"io.netty:netty-bom:4.2.30\"))",
            // A broad custom pattern that also matches the BOM; the built-in netty pattern leaves netty-bom out.
            """familyVersions { align.set(true); failOnViolation.set(true); families.put("netty", "io[.]netty:netty-.+") }""",
        )
        val result = runner().build()
        assertClean(result)
        assertTrue("netty-common-4.2.22.jar" in result.output && "netty-codec-http-4.2.22.jar" in result.output, result.output)
    }

    @Test
    fun `an invalid family pattern fails configuration with its key`() {
        fixture(split, """familyVersions { families.put("broken", "io.netty:(") }""")
        val result = runner().buildAndFail()
        assertTrue("broken" in result.output && "io.netty:(" in result.output, result.output)
    }

    @Test
    fun `a pom-only aggregator in a family is aligned like any member`() {
        module("example.lib:one:1")
        module("example.lib:one:2")
        module("example.lib:all:1", "example.lib:one:1", pomOnly = true)
        module("example.lib:all:2", "example.lib:one:2", pomOnly = true)
        module("example.lib:two:2")
        fixture(
            "implementation(\"example.lib:all:1\")\nimplementation(\"example.lib:two:2\")",
            """familyVersions { align.set(true); failOnViolation.set(true); families.set(mapOf("custom" to "example[.]lib:.+")) }""",
        )
        val result = runner().build()
        assertClean(result)
        assertTrue("one-2.jar" in result.output && "two-2.jar" in result.output, result.output)
    }

    @Test
    fun `an exclusion that matches no project path is reported`() {
        fixture(split, "$reportOnly\nfamilyVersions { excludeProjects(\"app\", \":ap\") }")
        val result = runner().build()
        assertTrue("'app' matches no project path; give the full path, e.g. ':app'" in result.output, result.output)
        assertTrue("':ap' matches no project path" in result.output && "'::ap'" !in result.output, result.output)
        assertSplit(result)
    }

    @Test
    fun `enabled false switches the gate and alignment off`() {
        fixture(split, "familyVersions { enabled.set(false) }")
        val result = runner().build()
        assertEquals(TaskOutcome.SKIPPED, result.task(":app:verifyFamilyVersions")?.outcome, result.output)
        assertFalse("Mixed versions" in result.output, result.output)
        assertTrue("netty-common-4.2.21.jar" in result.output, result.output)
        assertOffWarning(result, "in the build script")
    }

    @Test
    fun `the property switches the gate and alignment off with one warning`() {
        fixture(split)
        val result = runner(":check", ":app:showRuntime", "-P$ENABLED=false").build()
        assertEquals(TaskOutcome.SKIPPED, result.task(":app:verifyFamilyVersions")?.outcome, result.output)
        assertEquals(TaskOutcome.SKIPPED, result.task(":verifyFamilyVersions")?.outcome, result.output)
        assertFalse("Mixed versions" in result.output, result.output)
        assertTrue("netty-common-4.2.21.jar" in result.output, result.output)
        assertOffWarning(result, "by Gradle property $ENABLED=false (-P, gradle.properties or ORG_GRADLE_PROJECT_)")
    }

    @Test
    fun `the off warning is logged again when the configuration cache is reused`() {
        fixture(split)
        dir.resolve("gradle.properties").writeText("$ENABLED=false\n")
        assertOffWarning(runner().build(), "by Gradle property $ENABLED=false")
        val again = runner().build()
        assertTrue("Reusing configuration cache" in again.output, again.output)
        assertEquals(TaskOutcome.SKIPPED, again.task(":verifyFamilyVersions")?.outcome, again.output)
        assertEquals(TaskOutcome.SKIPPED, again.task(":app:verifyFamilyVersions")?.outcome, again.output)
        assertOffWarning(again, "by Gradle property $ENABLED=false")
    }

    @Test
    fun `a root with only the plugin warns once per build from the first skipped gate`() {
        // As in the README: the root applies no base plugin, so it has no check task and no root gate runs.
        fixture(split, rootPlugins = "")
        dir.resolve("gradle.properties").writeText("$ENABLED=false\n")
        val first = runner("check", "-x", "test").build()
        assertEquals(TaskOutcome.SKIPPED, first.task(":app:verifyFamilyVersions")?.outcome, first.output)
        assertOffWarning(first, "by Gradle property $ENABLED=false")
        val again = runner("check", "-x", "test").build()
        assertTrue("Reusing configuration cache" in again.output, again.output)
        assertOffWarning(again, "by Gradle property $ENABLED=false")
        assertOffWarning(runner(":app:check", "-x", "test").build(), "by Gradle property $ENABLED=false")
    }

    @Test
    fun `with the property false the warning names both possible sources`() {
        fixture(split, "familyVersions { enabled.set(false) }")
        assertOffWarning(
            runner(":check", "-P$ENABLED=false").build(),
            "in the build script (familyVersions.enabled) or by Gradle property $ENABLED=false " +
                "(-P, gradle.properties or ORG_GRADLE_PROJECT_)",
        )
    }

    @Test
    fun `a script that reads enabled before switching it off is not blamed on a true property`() {
        fixture(split, "familyVersions { if (enabled.get()) enabled.set(false) }")
        val result = runner(":check", "-P$ENABLED=true").build()
        assertOffWarning(result, "in the build script (familyVersions.enabled)")
        assertFalse("by Gradle property" in result.output, result.output)
    }

    @Test
    fun `an explicit DSL value wins over the property`() {
        fixture(split, "$reportOnly\nfamilyVersions { enabled.set(true) }")
        val result = runner(":check", ":app:showRuntime", "-P$ENABLED=false").build()
        assertSplit(result)
        assertFalse("are disabled" in result.output, result.output)
    }

    @Test
    fun `an invalid property value fails configuration naming the property`() {
        fixture(split)
        val result = runner(":check", "-P$ENABLED=flase").buildAndFail()
        assertTrue("$ENABLED" in result.output && "'flase'" in result.output, result.output)
    }

    @Test
    fun `a sourceless project that cannot resolve its classpath is not reported`() {
        // A root that applies a JVM plugin, has no sources and declares no repositories.
        val root = "apply(plugin = \"java\")\ndependencies { \"runtimeOnly\"(\"io.netty:netty-common:4.2.22\") }"
        listOf("8.9", "8.14.4").forEach { gradle ->
            fixture("implementation(\"example.lib:client:1\")", "familyVersions { failOnViolation.set(true) }", root)
            val result = runner(":verifyFamilyVersions", "--info", gradle = gradle).build()
            assertEquals(TaskOutcome.SUCCESS, result.task(":verifyFamilyVersions")?.outcome, gradle + result.output)
            assertEquals(TaskOutcome.SUCCESS, result.task(":app:verifyFamilyVersions")?.outcome, gradle + result.output)
            // Only the info line names the skipped classpath, with the reason.
            val lines = result.output.lines().filter { "not checked" in it }
            assertTrue(lines.any { "not checked on :runtimeClasspath:" in it }, gradle + result.output)
            assertTrue(lines.all { "has no JVM sources and no repositories" in it }, gradle + result.output)
        }
    }

    @Test
    fun `a sourceless project with a repository still reports an unresolved classpath`() {
        // A packaging module: no sources of its own, yet it declares a repository and ships a runtime classpath.
        // fixture() declares the ../repo repository in :app, which lacks the module.
        listOf("8.9", "8.14.4").forEach { gradle ->
            fixture("runtimeOnly(\"example.lib:missing:9\")", "familyVersions { failOnViolation.set(true) }")
            val failed = runner(":app:verifyFamilyVersions", gradle = gradle).buildAndFail()
            assertEquals(TaskOutcome.FAILED, failed.task(":app:verifyFamilyVersions")?.outcome, gradle + failed.output)
            assertTrue(
                "Family versions not checked on :app:runtimeClasspath: example.lib:missing did not resolve" in failed.output,
                gradle + failed.output,
            )
        }
    }

    @Test
    fun `a sourceless project with a repository fails on a conflict up to Gradle 8_13`() {
        // Up to 8.13 a conflict throws: this reaches the not-checked filter through the exception path.
        val conflict =
            "subprojects { configurations.matching { it.name == \"runtimeClasspath\" }" +
                ".configureEach { resolutionStrategy.failOnVersionConflict() } }"
        fixture(split + "\nimplementation(\"io.netty:netty-common:4.2.22\")", "familyVersions { failOnViolation.set(true) }", conflict)
        val failed = runner(":app:verifyFamilyVersions", gradle = "8.9").buildAndFail()
        assertEquals(TaskOutcome.FAILED, failed.task(":app:verifyFamilyVersions")?.outcome, failed.output)
        assertTrue(
            "Family versions not checked on :app:runtimeClasspath: Could not resolve all dependencies" in failed.output,
            failed.output,
        )
    }

    @Test
    fun `a sourceless project with repositories only in settings is skipped on a conflict up to Gradle 8_13`() {
        // Settings-level repositories leave project.repositories empty, so the exception path is filtered out.
        val conflict =
            "subprojects { configurations.matching { it.name == \"runtimeClasspath\" }" +
                ".configureEach { resolutionStrategy.failOnVersionConflict() } }"
        fixture(split + "\nimplementation(\"io.netty:netty-common:4.2.22\")", "familyVersions { failOnViolation.set(true) }", conflict)
        val app = dir.resolve("app/build.gradle.kts")
        app.writeText(app.readText().replace("repositories { maven { url = uri(\"../repo\") } }", ""))
        dir.resolve("settings.gradle.kts").appendText("dependencyResolutionManagement { repositories { maven { url = uri(\"repo\") } } }\n")
        val result = runner(":app:verifyFamilyVersions", "--info", gradle = "8.9").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":app:verifyFamilyVersions")?.outcome, result.output)
        val lines = result.output.lines().filter { "not checked" in it }
        assertTrue(lines.any { "not checked on :app:runtimeClasspath:" in it }, result.output)
        assertTrue(lines.all { "has no JVM sources and no repositories" in it }, result.output)
    }

    @Test
    fun `a classpath that fails to resolve is reported, not fatal, when report-only`() {
        val conflict =
            "subprojects { configurations.matching { it.name == \"runtimeClasspath\" }" +
                ".configureEach { resolutionStrategy.failOnVersionConflict() } }"
        // Gradle 8.14 stopped throwing on a failed graph: the conflicting module becomes an unresolved dependency.
        listOf("8.9", "8.14.4").forEach { gradle ->
            fixture(split + "\nimplementation(\"io.netty:netty-common:4.2.22\")", reportOnly, conflict, appSource = true)
            val result = runner(":check", gradle = gradle).build()
            assertTrue("Family versions not checked on :app:runtimeClasspath" in result.output, gradle + result.output)
            assertTrue("Conflict" in result.output, gradle + result.output)
            fixture(
                split + "\nimplementation(\"io.netty:netty-common:4.2.22\")",
                "familyVersions { failOnViolation.set(true) }",
                conflict,
                appSource = true,
            )
            val failed = runner(":check", gradle = gradle).buildAndFail()
            assertEquals(TaskOutcome.FAILED, failed.task(":app:verifyFamilyVersions")?.outcome, gradle)
        }
    }

    @Test
    fun `an unresolved module outside the families leaves the classpath not checked`() {
        fixture("runtimeOnly(\"example.lib:missing:9\")", reportOnly, appSource = true)
        val result = runner(":app:verifyFamilyVersions").build()
        assertTrue("not checked on :app:runtimeClasspath: example.lib:missing did not resolve" in result.output, result.output)
    }

    @Test
    fun `a conflict outside the families fails the gate on Gradle 8_14`() {
        // Gradle 8.14+ drops the failed module's subtree, which can hide a family split below it.
        module("example.lib:client:2")
        val conflict =
            "subprojects { configurations.matching { it.name == \"runtimeClasspath\" }" +
                ".configureEach { resolutionStrategy.failOnVersionConflict() } }"
        fixture(
            split + "\nimplementation(\"example.lib:client:2\")",
            "familyVersions { failOnViolation.set(true) }",
            conflict,
            appSource = true,
        )
        val failed = runner(":app:verifyFamilyVersions", gradle = "8.14.4").buildAndFail()
        assertTrue("example.lib:client did not resolve" in failed.output, failed.output)
    }

    @Test
    fun `independent modules are neither aligned nor reported`() {
        val independent =
            listOf(
                "io.netty:netty-tcnative-classes",
                "com.fasterxml.jackson.core:jackson-annotations",
                "io.micrometer:micrometer-tracing",
            )
        val members = listOf("io.netty:netty-common", "com.fasterxml.jackson.core:jackson-core", "io.micrometer:micrometer-core")
        independent.forEach { module("$it:1") }
        (independent + members).forEach { module("$it:2") }
        val dependencies = independent.map { "$it:1" } + members.map { "$it:2" }
        fixture(dependencies.joinToString("\n") { """implementation("$it")""" }, "familyVersions { align.set(true) }")
        val result = runner().build()
        assertClean(result)
        independent.forEach { assertTrue("${it.substringAfter(':')}-1.jar" in result.output, result.output) }
    }

    @Test
    fun `familyVersions excludeProjects skips alignment and detection by path`() {
        fixture(split, """familyVersions { align.set(true); excludeProjects(":app") }""")
        val result = runner().build()
        assertEquals(TaskOutcome.SKIPPED, result.task(":app:verifyFamilyVersions")?.outcome)
        assertFalse("Mixed versions" in result.output)
        assertTrue("netty-common-4.2.21.jar" in result.output, result.output)
    }

    @Test
    fun `a custom family replaces the defaults for both alignment and detection`() {
        module("example.lib:one:1")
        module("example.lib:one:2")
        module("example.lib:two:2")
        fixture(
            split + "\nimplementation(\"example.lib:one:1\")\nimplementation(\"example.lib:two:2\")",
            """familyVersions { align.set(true); families.set(mapOf("custom" to "example[.]lib:(one|two)")) }""",
        )
        val result = runner().build()
        assertClean(result)
        assertTrue("one-2.jar" in result.output && "netty-common-4.2.21.jar" in result.output, result.output)
    }

    @Test
    fun `test runtime is a separate opt-in classpath`() {
        val dependencies = split.replace("implementation(", "testImplementation(")
        fixture(dependencies, reportOnly)
        assertClean(runner().build())
        fixture(dependencies, "$reportOnly\nfamilyVersions { includeTests.set(true) }")
        assertSplit(runner().build(), "testRuntimeClasspath")
    }

    private fun assertOffWarning(
        result: BuildResult,
        how: String,
    ) {
        val warning = "Family version check and alignment are disabled"
        assertEquals(1, result.output.split(warning).size - 1, result.output)
        assertTrue(
            how in
                result.output
                    .substringAfter(warning)
                    .lineSequence()
                    .first(),
            result.output,
        )
    }

    private fun assertClean(result: BuildResult) {
        assertEquals(TaskOutcome.SUCCESS, result.task(":app:verifyFamilyVersions")?.outcome, result.output)
        assertFalse("Mixed versions" in result.output, result.output)
    }

    private fun assertSplit(
        result: BuildResult,
        configuration: String = "runtimeClasspath",
    ) {
        val expected =
            listOf(
                "Mixed versions of netty on :app:$configuration",
                "4.2.21: io.netty:netty-common",
                "4.2.22: io.netty:netty-codec-http",
                "./gradlew :app:dependencyInsight --configuration $configuration --dependency io.netty:netty-common",
                "./gradlew :app:dependencyInsight --configuration $configuration --dependency io.netty:netty-codec-http",
                "align.set(false)",
                """platform("io.netty:netty-bom:<version>")""",
            )
        expected.forEach { assertTrue(it in result.output, result.output) }
    }

    private fun runner(
        vararg tasks: String = arrayOf(":check", ":app:showRuntime"),
        gradle: String = "8.9",
    ) = GradleRunner
        .create()
        .withProjectDir(dir)
        .withPluginClasspath()
        .withGradleVersion(gradle)
        .apply {
            // Another Gradle version gets its own TestKit home: sharing one with the 8.9 daemons of the
            // other functional tests broke their Kotlin script compilation in CI.
            if (gradle != "8.9") withTestKitDir(File("build/tmp/test-kit-$gradle").absoluteFile)
        }.withArguments(*tasks, "--offline", "--configuration-cache", "--stacktrace")
        .forwardOutput()

    private fun fixture(
        dependencies: String,
        options: String = "",
        rootScript: String = "",
        appPlugins: String = "java",
        appSource: Boolean = false,
        rootPlugins: String = "base",
    ) {
        if (appSource) {
            dir.resolve("app/src/main/java/App.java").apply { parentFile.mkdirs() }.writeText("class App {}")
        }
        module("io.netty:netty-codec-http:4.2.22")
        module("io.netty:netty-common:4.2.21")
        module("io.netty:netty-common:4.2.22")
        module("example.lib:client:1", "io.netty:netty-common:4.2.21")
        dir.resolve("app").mkdirs()
        dir.resolve("settings.gradle.kts").writeText("rootProject.name = \"example\"\ninclude(\"app\")\n")
        dir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                $rootPlugins
                id("org.octopusden.octopus-quality")
            }
            octopusQuality {
                coverage { enabled.set(false) }
                $options
            }
            $rootScript
            """.trimIndent(),
        )
        dir.resolve("app/build.gradle.kts").writeText(
            """
            plugins { $appPlugins }
            repositories { maven { url = uri("../repo") } }
            dependencies {
                $dependencies
            }
            tasks.register("showRuntime") {
                inputs.files(configurations.runtimeClasspath)
                doLast { println(inputs.files.files.map { it.name }.sorted()) }
            }
            """.trimIndent(),
        )
    }

    private fun module(
        coordinate: String,
        dependency: String? = null,
        platform: Boolean = false,
        pomOnly: Boolean = false,
    ) {
        val (group, name, version) = coordinate.split(':')
        val folder = dir.resolve("repo/${group.replace('.', '/')}/$name/$version").apply { mkdirs() }
        val deps = dependency?.let { "<dependencies><dependency>${gav(it)}</dependency></dependencies>" }.orEmpty()
        val body =
            if (platform) {
                "<packaging>pom</packaging><dependencyManagement>$deps</dependencyManagement>"
            } else if (pomOnly) {
                "<packaging>pom</packaging>$deps"
            } else {
                JarOutputStream(folder.resolve("$name-$version.jar").outputStream()).close()
                deps
            }
        folder.resolve("$name-$version.pom").writeText("<project><modelVersion>4.0.0</modelVersion>${gav(coordinate)}$body</project>")
    }

    private fun gav(coordinate: String): String {
        val (group, name, version) = coordinate.split(':')
        return "<groupId>$group</groupId><artifactId>$name</artifactId><version>$version</version>"
    }
}
