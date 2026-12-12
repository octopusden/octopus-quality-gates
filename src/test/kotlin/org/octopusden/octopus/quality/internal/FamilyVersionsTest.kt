package org.octopusden.octopus.quality.internal

import org.junit.jupiter.api.Assertions.assertEquals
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
            )
        excluded.forEach { module -> assertTrue(defaultFamilies.values.none { Regex(it).matches(module) }, module) }
    }

    @Test
    fun `custom rule reports one insight command per version at root`() {
        val modules = mapOf("example.lib:a" to "1", "example.lib:b" to "1", "example.lib:c" to "2")
        val rules = mapOf("custom" to """example\.lib:.*""")
        val report = familyFindings(modules, rules, ":runtimeClasspath").single()
        assertTrue("1: example.lib:a, example.lib:b" in report)
        assertTrue("./gradlew :dependencyInsight --configuration runtimeClasspath --dependency example.lib:a" in report)
        assertEquals(2, report.lines().count { "dependencyInsight" in it })
        assertTrue("align.set(true)" in report)
        assertTrue(report.indexOf("align.set(true)") < report.indexOf("platform("))
    }
}
