package io.heapy.reflekt

import org.jetbrains.kotlin.compiler.plugin.devkit.runners.BackportedFirBlackBoxCodegenTestSpecBase
import org.jetbrains.kotlin.compiler.plugin.devkit.services.configurePlugin
import io.heapy.reflekt.plugin.Registrar

open class AbstractReflektTest : BackportedFirBlackBoxCodegenTestSpecBase({
    configurePlugin(Registrar())
})
