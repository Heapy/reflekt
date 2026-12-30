package boundary

import domain.Blank
import domain.CompanionEntry
import domain.PublicSignal
import io.heapy.reflekt.portable.catalogOf
import java.util.Optional
import java.util.OptionalDouble
import java.util.OptionalInt
import java.util.OptionalLong
import kotlin.reflect.KClass
import kotlin.reflect.full.isSubclassOf

interface Item
@PublicSignal class Box : Item
class Jar : Item
@PublicSignal class Note

private fun List<KClass<*>>.names() = map { it.simpleName }

fun main(args: Array<String>) {
    check(Blank::class.java.classLoader.getResource("publish/CompileOnlyMarker.class") == null)
    if (args.single() == "oracle") {
        fun items(vararg roots: KClass<*>) = roots.filter { it.isSubclassOf(Item::class) }.names()
        fun tagged(vararg roots: KClass<*>) = roots.filter { root -> root.annotations.any { it is PublicSignal } }.names()
        val first = listOf(CompanionEntry::class, Blank::class).names()
        val left = items(OptionalLong::class, Box::class, Note::class)
        val right = items(Jar::class, OptionalDouble::class)
        val front = tagged(OptionalInt::class, Note::class, Jar::class)
        val back = tagged(Box::class, Optional::class)
        val last = listOf(Blank::class, CompanionEntry::class).names()
        println("stock|$first|$left|$right|$front|$back|$last")
        return
    }
    val first = catalogOf(CompanionEntry::class, Blank::class).types.map { it.type.simpleName }
    val left = catalogOf(OptionalLong::class, Box::class, Note::class)
        .subtypesOf(Item::class).map { it.type.simpleName }
    val right = catalogOf(Jar::class, OptionalDouble::class)
        .subtypesOf(Item::class).map { it.type.simpleName }
    val front = catalogOf(OptionalInt::class, Note::class, Jar::class)
        .annotatedWith(PublicSignal::class).map { it.type.simpleName }
    val back = catalogOf(Box::class, Optional::class)
        .annotatedWith(PublicSignal::class).map { it.type.simpleName }
    val last = catalogOf(Blank::class, CompanionEntry::class).types.map { it.type.simpleName }
    println("stock|$first|$left|$right|$front|$back|$last")
}
