package io.heapy.reflekt

import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.jetbrains.kotlin.compiler.plugin.devkit.DevKitSupportPlugin
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.SubpluginOption

public class PortablePlugin : DevKitSupportPlugin(PluginInfo.PLUGIN_INFO) {
    override fun Project.shouldAddRuntimeDependency(): Boolean = false
    override fun Project.applyToCompilation(kotlinCompilation: KotlinCompilation<*>): Provider<List<SubpluginOption>> =
        provider { listOf(SubpluginOption("portable", "true")) }
}
