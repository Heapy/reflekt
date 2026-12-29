package query
import sample.HISTORY

annotation class Control
@Control class Refresh

// Keep the second K2 invocation observable even when the real query is left stale.
fun canary() = HISTORY + ":" + Refresh::class.annotations.size
