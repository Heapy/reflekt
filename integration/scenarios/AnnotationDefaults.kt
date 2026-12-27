package cases

private val annotationEvents = mutableListOf<String>()

enum class DeclaredGate {
    READY;
    init { annotationEvents += "direct" }
}

enum class InnerGate {
    READY;
    init { annotationEvents += "inner" }
}

enum class FailingGate {
    READY;
    init {
        annotationEvents += "nested"
        error("hidden gate")
    }
}

annotation class EmptyArrayDefault(val entries: Array<DeclaredGate> = [])
annotation class NonEmptyArrayDefault(val entries: Array<DeclaredGate> = [DeclaredGate.READY])
annotation class GateRecord(val entries: Array<InnerGate> = [])
annotation class RecordDefault(val record: GateRecord = GateRecord([InnerGate.READY]))
annotation class GateToken(val gate: FailingGate = FailingGate.READY)
annotation class NestedArrayDefault(val entries: Array<GateToken> = [GateToken()])

@EmptyArrayDefault([]) class EmptyGate
@NonEmptyArrayDefault([]) class OverriddenGate
@RecordDefault(GateRecord()) class ReplacedRecord
@NestedArrayDefault([]) class NestedGate

fun compareAnnotationDefaults() {
    check(annotationEvents.isEmpty())
    val empty = (EmptyGate::class.annotations.single() as EmptyArrayDefault).entries
    println("case enum-default empty " + empty.size + " " + annotationEvents)
    val direct = (OverriddenGate::class.annotations.single() as NonEmptyArrayDefault).entries
    println("case enum-default direct " + direct.size + " " + annotationEvents)
    val inner = (ReplacedRecord::class.annotations.single() as RecordDefault).record.entries
    println("case enum-default inner " + inner.size + " " + annotationEvents)
    val failure = runCatching { NestedGate::class.annotations }.exceptionOrNull()
    println("case enum-default nested " + (failure is ExceptionInInitializerError) + " " +
        failure?.cause?.message + " " + annotationEvents)
}
