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
    compareDefaultOrder()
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

private val defaultEvents = mutableListOf<String>()

enum class OmittedFlag { YES; init { defaultEvents += "omitted" } }
enum class ExplicitFlag { YES; init { defaultEvents += "explicit" } }
enum class UnreachedFlag { YES; init { defaultEvents += "unreached" } }
enum class ThrowingFlag {
    YES;
    init {
        defaultEvents += "failure"
        error("omitted default")
    }
}

annotation class Flags(val values: Array<OmittedFlag> = [OmittedFlag.YES])
annotation class WithFlags(val explicit: ExplicitFlag, val omitted: Flags = Flags())
annotation class WithFailure(val omitted: ThrowingFlag = ThrowingFlag.YES, val explicit: UnreachedFlag)

class OrderedNote {
    @WithFlags(ExplicitFlag.YES) fun read() = Unit
}

enum class PayloadGate { YES; init { defaultEvents += "payload" } }
enum class HiddenGate { YES; init { defaultEvents += "hidden" } }
enum class ExtraGate { YES; init { defaultEvents += "extra" } }
enum class SuppliedGate { YES; init { defaultEvents += "supplied" } }

annotation class SeveralDefaults(
    val supplied: SuppliedGate,
    val payload: PayloadGate = PayloadGate.YES,
    val hidden: Array<HiddenGate> = [HiddenGate.YES],
    val extra: ExtraGate = ExtraGate.YES,
)

class SeveralNote {
    @SeveralDefaults(extra = ExtraGate.YES, hidden = [], supplied = SuppliedGate.YES) fun read() = Unit
}

private fun compareSeveralDefaults() {
    val method = SeveralNote::read
    check(defaultEvents.isEmpty())
    val note = method.annotations.single() as SeveralDefaults
    val order = MemberOrder.names(SeveralDefaults::class.java).filterNot { it == "supplied" } + "supplied"
    check(defaultEvents == order) { "$defaultEvents != $order" }
    check(note.payload.name == "YES" && note.extra.name == "YES" && note.hidden.isEmpty())
    println("case annotation-defaults several ${defaultEvents.size} ${defaultEvents.last()}")
    defaultEvents.clear()
}

class FailingNote {
    @WithFailure(explicit = UnreachedFlag.YES) fun read() = Unit
}

private fun compareDefaultOrder() {
    compareSeveralDefaults()
    val read = OrderedNote::read
    check(defaultEvents.isEmpty())
    val note = read.annotations.single() as WithFlags
    println("case annotation-defaults nested $defaultEvents")
    check(note.omitted.values.single().name == "YES" && note.explicit.name == "YES")
    defaultEvents.clear()
    val failure = runCatching { FailingNote::read.annotations }.exceptionOrNull()
    check(failure is ExceptionInInitializerError && failure.cause is IllegalStateException)
    println("case annotation-defaults failing $defaultEvents")
    defaultEvents.clear()
}
