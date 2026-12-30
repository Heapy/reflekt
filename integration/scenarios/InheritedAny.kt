package cases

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

abstract class CustomStamp : MarkedEntry {
    @AnyMark("class") override fun equals(@AnyMark("class-other") other: Any?) = this === other
}

abstract class CustomBatch : CustomStamp()

private fun List<Annotation>.marks() = filterIsInstance<AnyMark>().map { it.source }

fun compareInheritedAnyAnnotations() {
    val owners = listOf(MarkedEntry::class, DerivedEntry::class, StampedEntry::class, BatchEntry::class,
        CustomStamp::class, CustomBatch::class)
    for (owner in owners) {
        val rows = owner.members.map { method ->
            val parameters = method.parameters.map { it.annotations.marks() }
            "${method.name}=${method.annotations.marks()}/$parameters"
        }.sorted()
        println("case inherited-any ${owner.simpleName} $rows")
    }
}
