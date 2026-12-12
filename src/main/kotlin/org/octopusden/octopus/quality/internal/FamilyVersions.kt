package org.octopusden.octopus.quality.internal

private data class Family(
    val pattern: String,
    val bom: String? = null,
)

private val builtIns =
    mapOf(
        "logback" to Family("""ch\.qos\.logback:.+"""),
        "spring" to
            Family(
                """org\.springframework:spring-(?:aop|aspects|beans|context|context-support|core|expression|instrument|""" +
                    "jcl|jdbc|jms|messaging|orm|oxm|r2dbc|test|tx|web|webflux|webmvc|websocket)",
                "org.springframework:spring-framework-bom",
            ),
        "netty" to Family("""io\.netty:netty-(?!tcnative).+""", "io.netty:netty-bom"),
        "coroutines" to Family("""org\.jetbrains\.kotlinx:kotlinx-coroutines-.+""", "org.jetbrains.kotlinx:kotlinx-coroutines-bom"),
        "bouncycastle" to Family("""org\.bouncycastle:.+-jdk18on"""),
        "jackson" to
            Family(
                """com\.fasterxml\.jackson(?:\.[^:]+)?:(?!jackson-annotations$).+""",
                "com.fasterxml.jackson:jackson-bom",
            ),
        "jackson3" to Family("""tools\.jackson(?:\.[^:]+)?:.+""", "tools.jackson:jackson-bom"),
        "micrometer" to Family("""io\.micrometer:micrometer-(?!tracing).+""", "io.micrometer:micrometer-bom"),
    )

internal val defaultFamilies = builtIns.mapValues { it.value.pattern }

internal fun familyFindings(
    modules: Map<String, String>,
    families: Map<String, String>,
    classpath: String,
): List<String> =
    families.mapNotNull { (name, pattern) ->
        val matcher = Regex(pattern)
        val versions = modules.keys.filter { matcher.matches(it) }.groupBy { modules.getValue(it) }
        if (versions.size < 2) return@mapNotNull null

        val task = classpath.substringBeforeLast(':') + ":dependencyInsight"
        val configuration = classpath.substringAfterLast(':')
        val bom = builtIns[name]?.takeIf { it.pattern == pattern }?.bom
        buildString {
            appendLine("Mixed versions of $name on $classpath")
            versions.toSortedMap().forEach { (version, members) ->
                val sorted = members.sorted()
                appendLine("  $version: ${sorted.joinToString()}")
                appendLine("    ./gradlew $task --configuration $configuration --dependency ${sorted.first()}")
            }
            append("  Enable octopusQuality { familyVersions { align.set(true) } }")
            append(". ")
            if (bom == null) {
                append("If the family publishes a BOM, use platform(...) to set a version floor.")
            } else {
                append("""Use platform("$bom:<version>") to set a version floor.""")
            }
        }
    }
