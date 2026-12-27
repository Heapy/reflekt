package kotlinx.reflect.lite.full

import kotlinx.reflect.lite.KCallable

suspend fun <T : Iterable<*>> KCallable<T>.callSuspend(vararg args: Any?): T =
    error("binary ${args.single()}")
