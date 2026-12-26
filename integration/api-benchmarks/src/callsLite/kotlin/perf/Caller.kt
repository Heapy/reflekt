package perf

import kotlinx.reflect.lite.KCallable
import kotlinx.reflect.lite.full.callSuspend

internal typealias Parameter = kotlinx.reflect.lite.KTypeParameter

internal suspend fun callHandler(method: KCallable<*>, target: Target, gate: Gate) =
    method.callSuspend(target, gate) as Int
