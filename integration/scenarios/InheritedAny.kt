package cases

import kotlin.reflect.KCallable

@Target(AnnotationTarget.FUNCTION, AnnotationTarget.VALUE_PARAMETER)
annotation class AnyMark(val source: String)

interface MarkedEntry {
    @AnyMark("interface") override fun equals(@AnyMark("other") other: Any?): Boolean
    @AnyMark("interface") override fun hashCode(): Int
    @AnyMark("interface") override fun toString(): String
    @AnyMark("overload") fun toString(@AnyMark("prefix") prefix: String): String
    @AnyMark("ordinary") fun match(@AnyMark("input") other: Any?): Boolean
}

interface DerivedEntry : MarkedEntry
abstract class StampedEntry : MarkedEntry
abstract class BatchEntry : StampedEntry()

abstract class ExplicitStamp : MarkedEntry {
    @AnyMark("abstract") abstract override fun equals(@AnyMark("abstract-other") other: Any?): Boolean
    @AnyMark("abstract") abstract override fun hashCode(): Int
    @AnyMark("abstract") abstract override fun toString(): String
}

abstract class ExplicitBatch : ExplicitStamp()

abstract class AbstractLabel {
    @AnyMark("base") abstract override fun toString(): String
}

abstract class EntryFirst : MarkedEntry, AbstractLabel()
abstract class LabelFirst : AbstractLabel(), MarkedEntry

abstract class CustomStamp : MarkedEntry {
    @AnyMark("class") override fun equals(@AnyMark("class-other") other: Any?) = this === other
}

abstract class CustomBatch : CustomStamp()

private fun List<Annotation>.marks() = filterIsInstance<AnyMark>().map { it.source }

// Only a physical Object method accepts a receiver unrelated to the queried type.
private fun KCallable<*>.callOnInt(): String = runCatching {
    when {
        name == "equals" -> call(1, 1)
        parameters.size == 1 && (name == "hashCode" || name == "toString") -> call(1)
        else -> return "-"
    }
}.fold({ it.toString() }, { it.javaClass.simpleName })

fun compareInheritedAnyAnnotations() {
    val owners = listOf(
        MarkedEntry::class, DerivedEntry::class, StampedEntry::class, BatchEntry::class,
        ExplicitStamp::class, ExplicitBatch::class, EntryFirst::class, LabelFirst::class,
        CustomStamp::class, CustomBatch::class,
    )
    for (owner in owners) {
        val rows = owner.members.map { method ->
            val parameters = method.parameters.map { it.annotations.marks() }
            val modality = when {
                method.isAbstract -> "abstract"
                method.isOpen -> "open"
                method.isFinal -> "final"
                else -> error(method.name)
            }
            "${method.name}=${method.annotations.marks()}/$parameters/$modality/${method.callOnInt()}"
        }.sorted()
        println("case inherited-any ${owner.simpleName} $rows")
    }
}
