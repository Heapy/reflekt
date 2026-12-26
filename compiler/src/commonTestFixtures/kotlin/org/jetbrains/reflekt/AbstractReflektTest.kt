package org.jetbrains.reflekt

import org.jetbrains.kotlin.compiler.plugin.devkit.runners.BackportedFirBlackBoxCodegenTestSpecBase
import org.jetbrains.kotlin.compiler.plugin.devkit.services.configurePlugin
import org.jetbrains.reflekt.plugin.Registrar

open class AbstractReflektTest : BackportedFirBlackBoxCodegenTestSpecBase({
    configurePlugin(Registrar())
})
