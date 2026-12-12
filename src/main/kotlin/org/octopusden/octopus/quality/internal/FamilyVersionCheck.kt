package org.octopusden.octopus.quality.internal

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

@DisableCachingByDefault(because = "Verification only logs or fails and produces no output files")
internal abstract class FamilyVersionCheck : DefaultTask() {
    @get:Input
    abstract val findings: ListProperty<String>

    @get:Input
    abstract val failOnViolation: Property<Boolean>

    @TaskAction
    fun verify() {
        val messages = findings.get()
        if (messages.isEmpty()) return

        val report = messages.joinToString("\n")
        if (failOnViolation.get()) throw GradleException(report)
        logger.warn(report)
    }
}
