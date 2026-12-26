package perf

import kotlin.reflect.KCallable
import kotlin.reflect.full.callSuspend

internal typealias Parameter = kotlin.reflect.KTypeParameter

internal suspend fun callHandler(method: KCallable<*>, target: Target, gate: Gate) =
    method.callSuspend(target, gate) as Int
