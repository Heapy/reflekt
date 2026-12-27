package kotlinx.reflect.lite.full

import kotlinx.reflect.lite.KCallable

private var reads = 0
private fun nextRead(): Int = ++reads

// The erased signature matches Lite. The stricter bound selects this source declaration.
suspend fun <T : CharSequence> KCallable<T>.callSuspend(vararg args: Any?): T =
    error("source ${nextRead()} ${args.single()}")
