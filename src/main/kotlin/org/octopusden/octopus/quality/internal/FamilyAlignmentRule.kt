package org.octopusden.octopus.quality.internal

import org.gradle.api.artifacts.CacheableRule
import org.gradle.api.artifacts.ComponentMetadataContext
import org.gradle.api.artifacts.ComponentMetadataRule
import org.gradle.api.artifacts.maven.PomModuleDescriptor
import javax.inject.Inject

@CacheableRule
internal abstract class FamilyAlignmentRule
    @Inject
    constructor(
        families: Map<String, String>,
    ) : ComponentMetadataRule {
        private val matchers = families.mapValues { Regex(it.value) }

        override fun execute(context: ComponentMetadataContext) {
            val id = context.details.id
            // A BOM is not a member of the family it manages: on the platform it would count as one.
            if (id.name.endsWith("-bom") || context.getDescriptor(PomModuleDescriptor::class.java)?.packaging == "pom") return
            val module = "${id.group}:${id.name}"
            matchers.forEach { (name, matcher) ->
                if (matcher.matches(module)) {
                    context.details.belongsTo("aligned-platform:$name:${id.version}")
                }
            }
        }
    }
