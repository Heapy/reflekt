package boundary

import domain.Alternate
import domain.BinarySignal
import domain.Blank
import domain.CompanionEntry
import domain.Published
import domain.PublicSignal
import domain.SourceSignal
import io.heapy.reflekt.portable.catalogOf
import java.util.Optional
import java.util.OptionalLong
import java.util.concurrent.atomic.LongAdder
import kotlin.reflect.KClass
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.createInstance

private fun List<KClass<*>>.names() = map { it.simpleName }

fun main(args: Array<String>) {
    check(Published::class.java.classLoader.getResource("publish/CompileOnlyMarker.class") == null)
    if (args.single() == "oracle") {
        // Full exposes runtime annotations. The producer declarations also carry SOURCE and BINARY tags.
        val visible = Published::class.annotations.map { it.annotationClass }
        val published = listOf(SourceSignal::class, BinarySignal::class) + visible
        val companion = CompanionEntry::class.annotations.map { it.annotationClass }
        val source = listOf(Published::class, Alternate::class).names()
        val runtime = listOf(Published::class, CompanionEntry::class).filter { t -> t.annotations.any { it is PublicSignal } }
        val bases = LongAdder::class.allSuperclasses.map { it.simpleName }.sortedBy { it }
        val concealed = Optional::class.java.declaredAnnotations.map { it.annotationClass.qualifiedName }
        val selected = listOf(OptionalLong::class, CompanionEntry::class).filter { Any::class in it.allSuperclasses }
        println("portable.binary|${published.names()}|${companion.names()}|$source|$source|${runtime.names()}|$bases|$concealed|" +
            Published::class.createInstance().key + "|" + selected.names())
        return
    }

    val stored = catalogOf(Published::class, Alternate::class, Blank::class, CompanionEntry::class,
        LongAdder::class, Optional::class)
    val selected = catalogOf(OptionalLong::class, CompanionEntry::class).subtypesOf(Any::class)
    val published = stored["domain.Published"]!!
    val companion = stored["domain.CompanionEntry"]!!
    val source = stored.annotatedWith(SourceSignal::class).map { it.type.simpleName }
    val literal = catalogOf(Published::class, Blank::class, Alternate::class, CompanionEntry::class)
        .annotatedWith(SourceSignal::class).map { it.type.simpleName }
    val runtime = stored.annotatedWith(PublicSignal::class).map { it.type.simpleName }
    val bases = stored["java.util.concurrent.atomic.LongAdder"]!!.ancestors.names().sortedBy { it }
    val concealed = stored["java.util.Optional"]!!.annotations.map { it.qualifiedName }
    println("portable.binary|${published.annotations.names()}|${companion.annotations.names()}|$source|$literal|" +
        "$runtime|$bases|$concealed|" + (published.create() as Published).key + "|" + selected.map { it.type.simpleName })
}
