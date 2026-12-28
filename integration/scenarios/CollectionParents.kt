package cases

import java.beans.beancontext.BeanContext
import kotlin.reflect.*
import kotlin.reflect.full.*

interface MutableRows<T> : MutableList<T>
interface InheritedRows : MutableRows<String?>
interface MutableValues : MutableCollection<Int>
interface MutableSequence : MutableIterable<String>
interface MutableCursor : MutableIterator<String>
interface MutablePositions : MutableListIterator<String>
interface MutablePairs : MutableMap.MutableEntry<String, Int>
interface MutableTable : MutableMap<String, Int>
interface MutableKeys : MutableSet<String>
interface DirectRows : MutableList<Int>
interface BothRows : DirectRows, MutableValues
interface PlainRows : List<Int>
interface BeanScope : BeanContext

private fun compareParents(name: String, type: KClass<*>, vararg expected: KType) {
    val inherited = type.allSupertypes.toList()
    val owners = expected.map { it.classifier }
    println("case collection-parents $name " + listOf(
        inherited == expected.toList(),
        inherited.map { it.classifier } == owners,
        type.allSuperclasses.toList() == owners,
    ))
}

fun compareCollectionParents() {
    val any = typeOf<Any>()
    val iterable = typeOf<Iterable<Int>>()
    val collection = typeOf<Collection<Int>>()
    compareParents("list", DirectRows::class, typeOf<MutableList<Int>>(), collection, iterable, any)
    compareParents("read", PlainRows::class, typeOf<List<Int>>(), collection, iterable, any)
    compareParents("collection", MutableValues::class, typeOf<MutableCollection<Int>>(), iterable, any)
    compareParents("sequence", MutableSequence::class, typeOf<MutableIterable<String>>(), any)
    compareParents("iterator", MutableCursor::class, typeOf<MutableIterator<String>>(), any)
    compareParents("positions", MutablePositions::class, typeOf<MutableListIterator<String>>(), typeOf<Iterator<String>>(), any)
    compareParents("entry", MutablePairs::class, typeOf<MutableMap.MutableEntry<String, Int>>(), any)
    compareParents("map", MutableTable::class, typeOf<MutableMap<String, Int>>(), any)
    compareParents("set", MutableKeys::class, typeOf<MutableSet<String>>(), typeOf<Collection<String>>(), typeOf<Iterable<String>>(), any)
    compareParents("generic", InheritedRows::class, typeOf<MutableRows<String?>>(), typeOf<MutableList<String?>>(),
        typeOf<Collection<String?>>(), typeOf<Iterable<String?>>(), any)
    // Two different Kotlin types on separate branches can have the same KClass.
    compareParents("diamond", BothRows::class, typeOf<DirectRows>(), typeOf<MutableList<Int>>(), collection,
        iterable, any, typeOf<MutableValues>(), typeOf<MutableCollection<Int>>())
    val raw = BeanScope::class.allSupertypes
    val owners = raw.map { it.classifier }
    println("case collection-raw " + listOf(
        owners.map { (it as KClass<*>).simpleName }, BeanScope::class.allSuperclasses.toList() == owners,
        raw.flatMap { it.arguments }.map { it == KTypeProjection.invariant(typeOf<Any?>()) },
    ))
    println("case collection-literal " + listOf(
        DirectRows::class.supertypes == listOf(typeOf<MutableList<Int>>(), any),
        DirectRows::class.allSupertypes.toList() == listOf(typeOf<MutableList<Int>>(), collection, iterable, any),
        DirectRows::class.allSuperclasses.toList() == listOf(List::class, Collection::class, Iterable::class, Any::class),
        typeOf<DirectRows>().isSubtypeOf(typeOf<MutableCollection<Int>>()),
        typeOf<DirectRows>().isSubtypeOf(typeOf<MutableIterable<Int>>()),
        typeOf<PlainRows>().isSubtypeOf(typeOf<MutableCollection<Int>>()),
    ))
}
