package harness

import kotlin.reflect.jvm.isAccessible

// A standalone runtime cannot construct the wrapper defined only by kotlin-reflect.
// Pin its precise cause, the denied call and the exact side effects before and after revocation.
open class Guarded {
    private fun secret(i: Int) = step("body", i + 1)
    protected fun hidden(i: Int) = step("body", i + 2)
}

private fun revoked(name: String): Any? {
    val fn = Guarded::class.members.single { it.name == name }
    val host = Guarded()
    fn.isAccessible = true
    step("grant", fn.call(host, 1))
    fn.isAccessible = false
    return fn.call(step("receiver", host), step("value", 2))
}

fun fullAccess() {
    observe("fullAccess", "private") { revoked("secret") }
    observe("fullAccess", "protected") { revoked("hidden") }
}
