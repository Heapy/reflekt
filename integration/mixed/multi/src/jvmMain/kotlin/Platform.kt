package mixed

import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

class Platform(val name: String = "JVM")
fun <T : Any> build(type: KClass<T>): T = type.primaryConstructor!!.callBy(emptyMap())
