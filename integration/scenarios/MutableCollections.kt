package cases

import kotlin.reflect.KType
import kotlin.reflect.full.cast
import kotlin.reflect.full.safeCast
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.isSubtypeOf
import kotlin.reflect.full.isSupertypeOf
import kotlin.reflect.typeOf

interface ReadRows<T> : List<T>
interface WriteRows<T> : MutableList<T>
interface Table<T>
interface MutableSource<T> : Table<MutableList<T>>
interface OptionalSource<T> : Table<T?>
interface ReversedRows<A, B> : MutableMap<B, A>
class SignatureRows {
    fun <T> write(values: MutableList<T>) = values
}

private fun relation(name: String, from: KType, to: KType) {
    val accepted = from.isSubtypeOf(to)
    check(accepted == to.isSupertypeOf(from)) { "$name has inconsistent subtype and supertype results" }
    println("case mutable $name $accepted")
}

class BottomTypes {
    fun nonGenericBottom(): List<Nothing> = emptyList()
    fun <T> genericBottom(): Pair<T, Nothing> = error("not called")
    fun <T> genericNullable(): Pair<T, Nothing?> = error("not called")
    fun <T> genericVoid(): Pair<T, Void> = error("not called")
}

private fun observeCast(label: String, input: Any?, call: () -> Any?) {
    val result = try {
        val value = call()
        if (value == null) "null" else if (value === input) "same" else "different"
    } catch (failure: Throwable) {
        failure.javaClass.name
    }
    println("case mutable-cast $label $result")
}

fun compareMutableTypes() {
    val rows = emptyList<String>()
    val table = emptyMap<String, Int>()
    val listClass = MutableList::class
    val mapClass = MutableMap::class
    observeCast("literal-list", rows) { MutableList::class.cast(rows) }
    observeCast("literal-safe-list", rows) { MutableList::class.safeCast(rows) }
    observeCast("variable-list", rows) { listClass.cast(rows) }
    observeCast("variable-safe-list", rows) { listClass.safeCast(rows) }
    observeCast("literal-map", table) { MutableMap::class.cast(table) }
    observeCast("variable-safe-map", table) { mapClass.safeCast(table) }
    observeCast("wrong-list", table) { listClass.cast(table) }
    observeCast("wrong-safe-map", rows) { mapClass.safeCast(rows) }
    observeCast("null", null) { listClass.cast(null) }
    observeCast("null-safe", null) { listClass.safeCast(null) }
    relation("void-string", typeOf<Void>(), typeOf<String>())
    relation("void-null", typeOf<Void?>(), typeOf<String?>())
    relation("void-toplevel", typeOf<Void>(), typeOf<Any>())
    relation("void-descendant", typeOf<String>(), typeOf<Void>())
    relation("void-argument", typeOf<List<Void>>(), typeOf<List<String>>())
    relation("enum-self", typeOf<Enum<*>>(), typeOf<Enum<*>>())
    relation("java-list-ro", typeOf<kotlin.collections.AbstractList<String>>(), typeOf<List<Any?>>())
    relation("mutable-map-iterator", typeOf<MutableMap.MutableEntry<String,Int>>(), typeOf<Map.Entry<Any, Number>>())
    relation("arrays-in", typeOf<Array<Any>>(), typeOf<Array<in String>>())
    relation("arrays-out", typeOf<Array<String>>(), typeOf<Array<out Any>>())
    relation("arrays-null", typeOf<Array<String?>>(), typeOf<Array<out String>>())
    relation("array-any", typeOf<Array<*>>(), typeOf<Array<out Any?>>())
    relation("java-exact-star", typeOf<java.util.ArrayList<*>>(), typeOf<MutableList<in Any>>())
    relation("java-deque", typeOf<java.util.ArrayDeque<in Int>>(), typeOf<MutableCollection<out Any>>())
    relation("array-lower", typeOf<Array<in Any?>>(), typeOf<Array<Any?>>())
    relation("map-readonly", typeOf<AbstractMap<String,Int>>(), typeOf<Map<Any,Number>>())
    relation("map-mutable", typeOf<AbstractMutableMap<String,Int>>(), typeOf<MutableMap<Any,Number>>())
    relation("map-mutable-base", typeOf<AbstractMutableMap<String,Int>>(), typeOf<Map<String,Number>>())
    relation("map-concrete", typeOf<LinkedHashMap<String,Int>>(), typeOf<HashMap<String?,Int?>>())
    relation("map-concrete-out", typeOf<LinkedHashMap<String,Int>>(), typeOf<Map<out CharSequence, Number>>())
    val bottom = typeOf<List<Nothing>>().arguments.single().type!!
    val optionalBottom = typeOf<List<Nothing?>>().arguments.single().type!!
    relation("bottom", bottom, typeOf<String>())
    relation("bottom-nullable", optionalBottom, typeOf<String?>())
    relation("bottom-nonnull", optionalBottom, typeOf<String>())
    relation("bottom-void", bottom, typeOf<Void>())
    relation("void-bottom", typeOf<Void>(), bottom)
    relation("void-optional", typeOf<Void>(), optionalBottom)
    relation("bottom-optional", bottom, optionalBottom)
    val declared = BottomTypes::class.declaredMemberFunctions.associateBy { it.name }
    for (name in listOf("nonGenericBottom", "genericBottom", "genericNullable", "genericVoid")) {
        val token = declared.getValue(name).returnType.arguments.last().type!!
        println("case bottom $name " + listOf(token == bottom, token == optionalBottom,
            token == typeOf<Void>(), token.isSubtypeOf(typeOf<String>()), token.isSubtypeOf(typeOf<String?>())))
    }
    relation("bottom-substituted", typeOf<OptionalSource<Nothing>>(), typeOf<Table<Nothing?>>())
    relation("bottom-wrong", typeOf<OptionalSource<Void>>(), typeOf<Table<Nothing?>>())
    relation("list-value", typeOf<MutableList<String>>(), typeOf<MutableList<Any>>())
    relation("list-read", typeOf<List<String>>(), typeOf<MutableList<String>>())
    relation("map-value", typeOf<MutableMap<String, String>>(), typeOf<MutableMap<String, Any>>())
    relation("list-view", typeOf<MutableList<String>>(), typeOf<List<Any>>())
    relation("list-star", typeOf<List<*>>(), typeOf<MutableList<*>>())
    relation("list-nullable", typeOf<List<String>>(), typeOf<MutableList<String>?>())
    relation("list-nullable-write", typeOf<MutableList<String>>(), typeOf<MutableList<String>?>())
    relation("list-nullable-read", typeOf<MutableList<String>?>(), typeOf<List<Any>?>())
    relation("list-type-null", typeOf<MutableList<String>?>(), typeOf<List<Any>>())
    relation("list-out", typeOf<MutableList<String>>(), typeOf<MutableList<out Any>>())
    relation("list-in", typeOf<MutableList<Any>>(), typeOf<MutableList<in String>>())
    relation("list-view-out", typeOf<List<String>>(), typeOf<MutableList<out Any>>())
    relation("list-barrier", typeOf<MutableList<out String>>(), typeOf<MutableList<String>>())
    relation("list-deep-read", typeOf<List<List<String>>>(), typeOf<List<MutableList<String>>>())
    relation("list-deep-write", typeOf<List<MutableList<String>>>(), typeOf<List<List<Any>>>())
    relation("collection", typeOf<MutableCollection<String>>(), typeOf<MutableCollection<Any>>())
    relation("collection-view", typeOf<MutableList<String>>(), typeOf<Collection<Any>>())
    relation("collection-write", typeOf<List<String>>(), typeOf<MutableCollection<*>>())
    relation("collection-set", typeOf<MutableSet<String>>(), typeOf<MutableCollection<Any>>())
    relation("set", typeOf<MutableSet<String>>(), typeOf<MutableSet<Any>>())
    relation("set-view", typeOf<MutableSet<String>>(), typeOf<Set<Any>>())
    relation("iterable", typeOf<MutableIterable<String>>(), typeOf<MutableIterable<Any>>())
    relation("iterable-read", typeOf<Iterable<String>>(), typeOf<MutableIterable<String>>())
    relation("iterator", typeOf<MutableIterator<String>>(), typeOf<MutableIterator<Any>>())
    relation("iterator-read", typeOf<Iterator<String>>(), typeOf<MutableIterator<String>>())
    relation("iterator-list", typeOf<MutableListIterator<String>>(), typeOf<MutableListIterator<Any>>())
    relation("iterator-list-view", typeOf<MutableListIterator<String>>(), typeOf<ListIterator<Any>>())
    relation("iterator-list-read", typeOf<ListIterator<String>>(), typeOf<MutableIterator<*>>())
    relation("map-read", typeOf<Map<String, String>>(), typeOf<MutableMap<String, String>>())
    relation("map-key", typeOf<MutableMap<String, String>>(), typeOf<Map<Any, Any>>())
    relation("map-view", typeOf<MutableMap<String, String>>(), typeOf<Map<String, Any>>())
    relation("entry", typeOf<MutableMap.MutableEntry<String, String>>(), typeOf<MutableMap.MutableEntry<String, Any>>())
    relation("entry-read", typeOf<Map.Entry<String, String>>(), typeOf<MutableMap.MutableEntry<String, String>>())
    relation("entry-view", typeOf<MutableMap.MutableEntry<String, String>>(), typeOf<Map.Entry<Any, Any>>())
    relation("indexed-read", typeOf<ReadRows<String>>(), typeOf<MutableList<*>>())
    relation("indexed-inherit", typeOf<ReadRows<String>>(), typeOf<MutableCollection<String>>())
    relation("indexed-write", typeOf<WriteRows<String>>(), typeOf<MutableList<String>>())
    relation("indexed-variant", typeOf<WriteRows<String>>(), typeOf<MutableList<Any>>())
    relation("indexed-nested", typeOf<MutableSource<String>>(), typeOf<Table<MutableList<String>>>())
    relation("java-list", typeOf<java.util.ArrayList<String>>(), typeOf<MutableList<String>>())
    relation("java-invariant", typeOf<java.util.ArrayList<String>>(), typeOf<MutableList<Any>>())
    relation("java-read", typeOf<java.util.LinkedList<String>>(), typeOf<List<Any>>())
    relation("java-map", typeOf<java.util.HashMap<String, String>>(), typeOf<MutableMap<String, String>>())
    relation("java-value", typeOf<java.util.HashMap<String, String>>(), typeOf<MutableMap<String, Any>>())
    relation("java-set", typeOf<java.util.TreeSet<String>>(), typeOf<MutableSet<String>>())
    relation("java-entry", typeOf<java.util.AbstractMap.SimpleEntry<String, String>>(), typeOf<MutableMap.MutableEntry<String, Any>>())
    relation("java-star", typeOf<java.util.ArrayList<*>>(), typeOf<List<Any>>())
    relation("java-in", typeOf<java.util.ArrayList<in String>>(), typeOf<MutableList<out Any>>())
    relation("java-out", typeOf<java.util.ArrayList<out Any?>>(), typeOf<List<Any>>())
    relation("java-top", typeOf<java.util.ArrayList<in Any>>(), typeOf<MutableList<Any>>())
    relation("java-neg", typeOf<java.util.ArrayList<in Any>>(), typeOf<MutableList<Any?>>())
    relation("java-map-star", typeOf<java.util.HashMap<String, *>>(), typeOf<Map<String, Any>>())
    relation("kotlin-top", typeOf<MutableList<in Any?>>(), typeOf<MutableList<Any?>>())
    relation("kotlin-in", typeOf<MutableList<in Any>>(), typeOf<List<Any>>())
    relation("star-invariant", typeOf<MutableList<*>>(), typeOf<MutableList<Any?>>())
    relation("java-alias", typeOf<MutableList<in String>>(), typeOf<java.util.List<in String>>())
    relation("java-abstract", typeOf<java.util.AbstractList<String>>(), typeOf<MutableList<String>>())
    relation("abstract", typeOf<AbstractList<String>>(), typeOf<List<Any>>())
    relation("abstract-read", typeOf<AbstractList<String>>(), typeOf<MutableList<*>>())
    relation("indexed-optional", typeOf<OptionalSource<MutableList<String>>>(), typeOf<Table<MutableList<String>?>>())
    relation("indexed-reverse", typeOf<ReversedRows<Int, String>>(), typeOf<MutableMap<String, Int>>())
    relation("indexed-reject", typeOf<ReversedRows<Int, String>>(), typeOf<MutableMap<Int, String>>())
    relation("java-parent", typeOf<java.util.ArrayList<String>>(), typeOf<java.util.AbstractList<String?>>())
    relation("java-exact", typeOf<java.util.ArrayList<String>>(), typeOf<MutableList<String?>>())
    relation("java-parent-direct", typeOf<java.util.AbstractList<String>>(), typeOf<MutableList<String?>>())
    relation("java-parent-null", typeOf<java.util.ArrayList<String?>>(), typeOf<java.util.AbstractList<String>>())
    relation("java-parent-in", typeOf<java.util.ArrayList<in Any>>(), typeOf<java.util.AbstractList<in Any?>>())
    relation("java-parent-entry", typeOf<java.util.AbstractMap.SimpleEntry<String, String>>(), typeOf<MutableMap.MutableEntry<String, String?>>())
    relation("java-parent-map", typeOf<java.util.HashMap<String, String>>(), typeOf<java.util.AbstractMap<String?, String?>>())
    relation("java-parent-set", typeOf<java.util.AbstractSet<String>>(), typeOf<MutableSet<String?>>())
    val write = SignatureRows::class.declaredMemberFunctions.single { it.name == "write" }
    relation("generic-return", write.returnType, typeOf<MutableList<*>>())
    relation("generic-parameter", write.parameters.last().type, typeOf<MutableList<*>>())
}
