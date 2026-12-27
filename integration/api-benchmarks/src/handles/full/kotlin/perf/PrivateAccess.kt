package perf

import kotlin.reflect.KCallable
import kotlin.reflect.jvm.isAccessible

internal fun openAccess(handle: KCallable<*>, enabled: Boolean) {
    handle.isAccessible = enabled
    check(handle.isAccessible == enabled)
}
