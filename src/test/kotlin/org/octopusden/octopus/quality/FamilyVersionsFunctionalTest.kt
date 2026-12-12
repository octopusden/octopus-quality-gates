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

class FamilyVersionsFunctionalTest {
    @TempDir
    lateinit var dir: File

    private val split =
        """
        implementation("io.netty:netty-codec-http:4.2.22")
        implementation("example.lib:client:1")
        """.trimIndent()

    @Test
    fun `check warns with selected modules and insight commands and reuses configuration cache`() {
        fixture(split)
        assertSplit(runner().build())
        val again = runner().build()
        assertTrue("Reusing configuration cache" in again.output, again.output)
        assertEquals(TaskOutcome.SUCCESS, again.task(":verifyFamilyVersions")?.outcome, again.output)
        assertEquals(TaskOutcome.SUCCESS, again.task(":app:verifyFamilyVersions")?.outcome, again.output)
        assertSplit(again)
    }

    @Test
    fun `enforcement fails check on a transitive split`() {
        fixture(split, "familyVersions { failOnViolation.set(true) }")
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
        fixture(split + "\nimplementation(platform(\"io.netty:netty-bom:4.2.22.1\"))")
        assertClean(runner().build())
    }

    @Test
    fun `alignment upgrades the transitive dependency and survives cache reuse`() {
        fixture(split, "familyVersions { align.set(true); failOnViolation.set(true) }")
        val first = runner().build()
        assertClean(first)
        assertTrue("netty-common-4.2.22.jar" in first.output, first.output)
        val again = runner().build()
        assertClean(again)
        assertTrue("Reusing configuration cache" in again.output, again.output)
        assertTrue("netty-common-4.2.22.jar" in again.output, again.output)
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
    fun `excludeProjects skips alignment and detection by path`() {
        fixture(split, """excludeProjects(":app"); familyVersions { align.set(true) }""")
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
        fixture(dependencies)
        assertClean(runner().build())
        fixture(dependencies, "familyVersions { includeTests.set(true) }")
        assertSplit(runner().build(), "testRuntimeClasspath")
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
                "align.set(true)",
                """platform("io.netty:netty-bom:<version>")""",
            )
        expected.forEach { assertTrue(it in result.output, result.output) }
    }

    private fun runner() =
        GradleRunner
            .create()
            .withProjectDir(dir)
            .withPluginClasspath()
            .withGradleVersion("8.9")
            .withArguments(":check", ":app:showRuntime", "--offline", "--configuration-cache", "--stacktrace")
            .forwardOutput()

    private fun fixture(
        dependencies: String,
        options: String = "",
    ) {
        module("io.netty:netty-codec-http:4.2.22")
        module("io.netty:netty-common:4.2.21")
        module("io.netty:netty-common:4.2.22")
        module("example.lib:client:1", "io.netty:netty-common:4.2.21")
        dir.resolve("app").mkdirs()
        dir.resolve("settings.gradle.kts").writeText("rootProject.name = \"example\"\ninclude(\"app\")\n")
        dir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                base
                id("org.octopusden.octopus-quality")
            }
            octopusQuality {
                coverage { enabled.set(false) }
                $options
            }
            """.trimIndent(),
        )
        dir.resolve("app/build.gradle.kts").writeText(
            """
            plugins { java }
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
    ) {
        val (group, name, version) = coordinate.split(':')
        val folder = dir.resolve("repo/${group.replace('.', '/')}/$name/$version").apply { mkdirs() }
        val deps = dependency?.let { "<dependencies><dependency>${gav(it)}</dependency></dependencies>" }.orEmpty()
        val body =
            if (platform) {
                "<packaging>pom</packaging><dependencyManagement>$deps</dependencyManagement>"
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
