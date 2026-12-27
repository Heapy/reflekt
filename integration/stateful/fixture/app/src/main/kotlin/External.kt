package app

import external.Extension
import kotlin.reflect.full.createInstance

fun external() = Extension::class.createInstance().token
