package cases

import kotlin.reflect.KType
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

fun compareMutableTypes() {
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
