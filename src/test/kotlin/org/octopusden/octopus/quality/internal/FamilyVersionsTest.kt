package org.octopusden.octopus.quality.internal

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FamilyVersionsTest {
    @Test
    fun `each built-in matches only its own release line`() {
        val members =
            mapOf(
                "logback" to "ch.qos.logback:logback-classic",
                "spring" to "org.springframework:spring-context-support",
                "netty" to "io.netty:netty-codec-http",
                "coroutines" to "org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm",
                "bouncycastle" to "org.bouncycastle:bcprov-jdk18on",
                "jackson" to "com.fasterxml.jackson.dataformat:jackson-dataformat-yaml",
                "jackson3" to "tools.jackson.core:jackson-databind",
                "micrometer" to "io.micrometer:micrometer-commons",
            )
        assertEquals(members.keys, defaultFamilies.keys)
        members.forEach { (name, module) ->
            assertEquals(setOf(name), defaultFamilies.filterValues { Regex(it).matches(module) }.keys, module)
        }
    }

    @Test
    fun `independent lines are excluded`() {
        val excluded =
            listOf(
                "org.springframework:spring-retry",
                "org.springframework:spring-webmvc-extra",
                "io.netty:netty",
                "io.netty:netty-tcnative-classes",
                "org.jetbrains.kotlin:kotlin-stdlib-jdk8",
                "org.jetbrains.kotlinx:kotlinx-serialization-core",
                "org.bouncycastle:bcprov-jdk15on",
                "com.fasterxml.jackson.core:jackson-annotations",
                "io.micrometer:micrometer-tracing-bridge",
                "io.micrometer:context-propagation",
                "io.netty:netty-jni-util",
                "ch.qos.logback:logback-scoped-mdc",
            )
        excluded.forEach { module -> assertTrue(defaultFamilies.values.none { Regex(it).matches(module) }, module) }
    }

    @Test
    fun `a module's own patch release is not a split`() {
        val jackson =
            mapOf("com.fasterxml.jackson.core:jackson-core" to "2.18.4.1", "com.fasterxml.jackson.core:jackson-databind" to "2.18.4")
        val bouncycastle = mapOf("org.bouncycastle:bcprov-jdk18on" to "1.85.2", "org.bouncycastle:bcpkix-jdk18on" to "1.85")
        assertEquals(emptyList<String>(), familyFindings(jackson + bouncycastle, defaultFamilies, ":app:runtimeClasspath"))
    }

    @Test
    fun `a qualifier or a dotless base is not a patch release`() {
        listOf("2.18.4-RC1" to "2.18.4", "2.18.4.1-SNAPSHOT" to "2.18.4", "3" to "3.1").forEach { (core, databind) ->
            val modules =
                mapOf("com.fasterxml.jackson.core:jackson-core" to core, "com.fasterxml.jackson.core:jackson-databind" to databind)
            assertEquals(1, familyFindings(modules, defaultFamilies, ":app:runtimeClasspath").size, core)
        }
    }

    @Test
    fun `different patch releases are a split`() {
        listOf("2.18.5", "2.18.5.1").forEach { other ->
            val modules =
                mapOf("com.fasterxml.jackson.core:jackson-core" to other, "com.fasterxml.jackson.core:jackson-databind" to "2.18.4")
            assertEquals(1, familyFindings(modules, defaultFamilies, ":app:runtimeClasspath").size, other)
        }
    }

    @Test
    fun `with alignment on the advice names the pins that defeat it`() {
        val modules = mapOf("example.lib:a" to "1", "example.lib:b" to "2")
        val report = familyFindings(modules, mapOf("custom" to """example\.lib:.*"""), ":runtimeClasspath", aligned = true).single()
        assertFalse("align.set(false)" in report, report)
        listOf("missing at the selected version", "first release", "rulesMode", "before the rule", "force", "strictly", "enforcedPlatform")
            .forEach { assertTrue(it in report, report) }
    }

    @Test
    fun `family entries are validated`() {
        validateFamilies(defaultFamilies)
        assertThrows(IllegalArgumentException::class.java) { validateFamilies(mapOf("a:b" to "x:y")) }
        assertThrows(IllegalArgumentException::class.java) { validateFamilies(mapOf("ok" to "x:(y")) }
    }

    @Test
    fun `custom rule reports one insight command per version at root`() {
        val modules = mapOf("example.lib:a" to "1", "example.lib:b" to "1", "example.lib:c" to "2")
        val rules = mapOf("custom" to """example\.lib:.*""")
        val report = familyFindings(modules, rules, ":runtimeClasspath").single()
        assertTrue("1: example.lib:a, example.lib:b" in report)
        assertTrue("./gradlew :dependencyInsight --configuration runtimeClasspath --dependency example.lib:a" in report)
        assertEquals(2, report.lines().count { "dependencyInsight" in it })
        // Alignment is on by default, so off means switched off on purpose.
        val hint = "Alignment is off (familyVersions { align.set(false) }); on by default, it selects one version per family."
        assertTrue(hint in report, report)
        assertFalse("Enable" in report, report)
        assertTrue(report.indexOf("align.set(false)") < report.indexOf("platform("))
    }
}
