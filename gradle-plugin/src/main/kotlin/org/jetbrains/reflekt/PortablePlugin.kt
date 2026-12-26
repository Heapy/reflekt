package org.jetbrains.reflekt

import org.gradle.api.Project
import org.jetbrains.kotlin.compiler.plugin.devkit.DevKitSupportPlugin
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.SubpluginOption

class PortablePlugin : DevKitSupportPlugin(PluginInfo.PLUGIN_INFO) {
    override fun Project.shouldAddRuntimeDependency() = false
    override fun Project.applyToCompilation(kotlinCompilation: KotlinCompilation<*>) =
        provider { listOf(SubpluginOption("portable", "true")) }
}
