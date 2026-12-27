package probe

import kotlinx.reflect.lite.KClass
import kotlinx.reflect.lite.full.primaryConstructor
import kotlinx.reflect.lite.jvm.kotlin

fun <T : Any> mirror(clazz: Class<T>) = clazz.kotlin
fun <T : Any> primary(type: KClass<T>) = type.primaryConstructor

// Lite has no equivalents for the Full collection extensions.
fun checkViews() {
    check(mirror(Reply::class.java).members.single { it.name == WRITE }.parameters.size == 4)
}
