package app

import io.heapy.reflekt.Reflekt

fun construct() = Reflekt.createInstance<Model>().n
