package boundary

import external.InternalPaths
import kotlin.reflect.KCallable
import kotlin.reflect.KClass
import kotlin.reflect.KVisibility
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.memberProperties

open class Branch : InternalPaths.Methods() { fun local() = 3 }
class Leaf : Branch()
class Fields : InternalPaths.Properties()
class Mutable : InternalPaths.PublicOverride()
class Shadow : InternalPaths.Shadow()
class Own : InternalPaths.Shadow() { override fun key() = 87 }
class Published : InternalPaths.Published()

// A Java intermediate may have no index. In that case consult the indexed Kotlin contract.
private inline fun lookup(contract: KClass<*>, read: () -> Collection<KCallable<*>>) =
    try { read() } catch (missing: UnsupportedOperationException) {
        if ("Index the declaration" !in missing.message.orEmpty()) throw missing
        contract.members
    }

private fun Collection<KCallable<*>>.hidden(receiver: Any) = filter { it.name == "hidden" }.map {
    val result = if (it.parameters.size == 2) it.call(receiver, "row") else it.call(receiver)
    "${it.visibility}:$result"
}.sorted()

private fun Collection<KCallable<*>>.keys(receiver: Any) =
    filter { it.name == "key" && it.visibility == KVisibility.PUBLIC }.map { it.call(receiver) }

fun main() {
    val branch = lookup(raw.MethodParent::class) { Branch::class.memberFunctions }
    val overloads = branch.count { it.name == "hidden" }
    // Report the discovered count even if dispatch needs the complete contract.
    val contract = raw.MethodParent::class.memberFunctions
    val dispatch = if (overloads == contract.count { it.name == "hidden" }) branch else contract
    val methods = dispatch.hidden(Branch())
    val inherited = lookup(raw.MethodParent::class) { Leaf::class.members }.hidden(Leaf())
    val local = Branch::class.declaredMemberFunctions.map { it.name }
    val fields = lookup(raw.PropertyParent::class) { Fields::class.memberProperties }.hidden(Fields())
    val mutable = Mutable::class.memberProperties.hidden(Mutable())
    val answer = Shadow::class.memberProperties.filter { it.name == "answer" }.map { it.call(Shadow()) }
    val own = Own::class.memberFunctions.keys(Own())
    val published = Published::class.memberFunctions.keys(Published())
    println("internal.paths|$overloads|$methods|$inherited|$local|$fields|$mutable|$answer|$own|$published")
}
