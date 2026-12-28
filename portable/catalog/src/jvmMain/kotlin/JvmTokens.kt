package io.heapy.reflekt.portable

import kotlin.reflect.KClass

/** Resolve a statically known, non-public JVM token without initializing its class. */
@PublishedApi
@JvmSynthetic
internal inline fun <reified Owner : Any> generatedJvmToken(binaryName: String): KClass<*> =
    Class.forName(binaryName, false, Owner::class.java.classLoader).kotlin

@PublishedApi
@JvmSynthetic
internal fun generatedJvmAncestor(owner: KClass<*>, depth: Int): KClass<*> {
    var type: Class<*> = owner.java
    repeat(depth) { type = checkNotNull(type.superclass) }
    return type.kotlin
}
