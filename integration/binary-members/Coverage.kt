package frozen

import kotlin.reflect.*
import kotlin.reflect.full.*
import shared.*

open class FunctionChild : FunctionBase() { fun mine() = 1 }
class FunctionLeaf : FunctionChild()
class PropertyCoverage : PropertyBase()
class PrivateChild : PrivateBase()

open class JavaKeyRelay : external.InternalPaths.Shadow()
class RelayedKey : JavaKeyRelay() { override fun key() = 87 }
class DirectKey : external.InternalPaths.Shadow() { override fun key() = 87 }

private fun checkJavaKeys(incomplete: Boolean) {
    fun verify(receiver: Any, rows: Collection<KFunction<*>>) {
        val key = rows.single { it.name == "key" }
        check(key.visibility == KVisibility.PUBLIC && key.call(receiver) == 87)
    }
    verify(DirectKey(), DirectKey::class.memberFunctions)
    val receiver = RelayedKey()
    verify(receiver, RelayedKey::class.declaredMemberFunctions)
    // Full 2.5 exposes both keys on the relay. The unindexed Java edge cannot supply that group.
    val rows = runCatching { RelayedKey::class.memberFunctions }
    if (incomplete) {
        val missing = rows.exceptionOrNull()
        check(missing is UnsupportedOperationException && "Index the declaration" in missing.message.orEmpty())
    } else verify(receiver, rows.getOrThrow())
}

private inline fun expect(missing: Boolean, names: List<String>, query: () -> Collection<KCallable<*>>) {
    if (missing) {
        try {
            query()
            error("An incomplete group was returned")
        } catch (_: UnsupportedOperationException) {
            return
        }
    }
    val actual = query().map { it.name }.sorted()
    check(actual == names.sorted()) { "$actual instead of $names" }
}

fun main(args: Array<String>) {
    checkJavaKeys(incomplete = args[1] == "bare" && args[2].startsWith("2.5."))
    val changed = args[0] == "v2"
    val missing = changed && args[1] == "bare"
    val inherited = listOf("equals", "hashCode", "toString")
    val methods = inherited + listOf("mine", "old") + if (changed) listOf("find") else emptyList()
    expect(missing, methods) { FunctionChild::class.memberFunctions }
    for (owner in listOf(FunctionChild::class, FunctionLeaf::class)) {
        expect(missing, methods) { owner.memberFunctions }
        expect(missing, methods + "kept") { owner.members }
        expect(false, listOf("kept")) { owner.memberProperties }
        expect(false, if (owner == FunctionChild::class) listOf("mine") else emptyList()) { owner.declaredMembers }
    }
    expect(missing, if (changed) listOf("marker") else emptyList()) { PropertyCoverage::class.memberExtensionProperties }
    expect(false, inherited + "kept") { PropertyCoverage::class.memberFunctions }
    // A private omission does not hide a new method or keep a removed one in a frozen child.
    expect(false, inherited + if (changed) "after" else "before") { PrivateChild::class.memberFunctions }
    println("coverage " + args.joinToString())
}
