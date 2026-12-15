package org.octopusden.octopus.quality.internal

private data class Family(
    val pattern: String,
    val bom: String? = null,
)

private val builtIns =
    mapOf(
        "logback" to Family("""ch\.qos\.logback:logback-(?:access|classic|core)"""),
        "spring" to
            Family(
                """org\.springframework:spring-(?:aop|aspects|beans|context|context-support|core|expression|instrument|""" +
                    "jcl|jdbc|jms|messaging|orm|oxm|r2dbc|test|tx|web|webflux|webmvc|websocket)",
                "org.springframework:spring-framework-bom",
            ),
        "netty" to Family("""io\.netty:netty-(?:all|buffer|codec.*|common|handler.*|resolver.*|transport.*)""", "io.netty:netty-bom"),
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

private val familyKey = Regex("""[A-Za-z0-9._-]+""")

/** Fails at configuration time on a family key that cannot name a platform, or on an invalid regex. */
internal fun validateFamilies(families: Map<String, String>) {
    families.forEach { (name, pattern) ->
        require(familyKey.matches(name)) { "octopusQuality.familyVersions: family key '$name' must match ${familyKey.pattern}" }
        try {
            Regex(pattern)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("octopusQuality.familyVersions: family '$name' has an invalid regex: ${e.message}", e)
        }
    }
}

/**
 * The release a version belongs to. A module's own patch release (jackson-databind 2.18.4.1 next to the
 * family's 2.18.4, bcprov 1.85.2 next to 1.85) is published for that module alone, so it counts as the
 * release it patches.
 */
private fun release(
    version: String,
    versions: Set<String>,
): String =
    versions.firstOrNull { base ->
        base.contains('.') && version.startsWith("$base.") && version.substring(base.length + 1).all(Char::isDigit)
    } ?: version

internal fun familyFindings(
    modules: Map<String, String>,
    families: Map<String, String>,
    classpath: String,
    aligned: Boolean = false,
): List<String> =
    families.mapNotNull { (name, pattern) ->
        val matcher = Regex(pattern)
        val versions = modules.keys.filter { matcher.matches(it) }.groupBy { modules.getValue(it) }
        val releases = versions.keys.mapTo(HashSet()) { release(it, versions.keys) }
        if (releases.size < 2) return@mapNotNull null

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
            if (aligned) {
                append("  Alignment is on, yet the versions differ: a module is missing at the selected version and keeps its own ")
                append("(for example, a pin older than that module's first release), or the rule did not apply to this project ")
                append("(a settings rulesMode other than PREFER_PROJECT, ")
                append("or the configuration was resolved before the rule was registered). ")
                append("Otherwise a force, a strictly (or !! in a version catalog) or an enforcedPlatform pin does not split an aligned ")
                append("family: it pulls the whole family down to the pinned version.")
            } else {
                append("  Alignment is off (familyVersions { align.set(false) }); on by default, it selects one version per family. ")
                if (bom == null) {
                    append("If the family publishes a BOM, use platform(...) to set a version floor.")
                } else {
                    append("""Use platform("$bom:<version>") to set a version floor.""")
                }
            }
        }
    }
