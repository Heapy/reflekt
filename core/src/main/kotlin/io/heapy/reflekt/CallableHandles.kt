package io.heapy.reflekt

import io.heapy.reflekt.resolution.lookup
import kotlin.reflect.KCallable
import kotlin.reflect.KFunction

@Suppress("UNCHECKED_CAST")
fun <T> indexedFunction(reference: KFunction<T>): KFunction<T> =
    reference.lookup() as? KFunction<T> ?: reference

@Suppress("UNCHECKED_CAST")
fun <T> indexedCallable(reference: KCallable<T>): KCallable<T> =
    reference.lookup() as? KCallable<T> ?: reference
