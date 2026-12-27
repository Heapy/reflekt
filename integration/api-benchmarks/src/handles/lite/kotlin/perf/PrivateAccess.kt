package perf

import kotlinx.reflect.lite.KCallable
import kotlinx.reflect.lite.full.isAccessible

internal fun openAccess(handle: KCallable<*>, enabled: Boolean) {
    handle.isAccessible = enabled
    check(handle.isAccessible == enabled)
}
