package cases

import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.callSuspendBy
import kotlin.reflect.jvm.isAccessible

open class RestrictedDefaults {
    protected open fun sum(a: Int = 1, b: Int = 2, c: Int = 3, d: Int = 4) = a + b + c + d
}

open class DirectAccess : RestrictedDefaults() {
    public override fun sum(a: Int, b: Int, c: Int, d: Int) = super.sum(a, b, c, d) + 10
    private var calls = 0
    private val name = "raw"
    fun getName() = "public:$name"
    private var secret = 7
    private var custom = 11
        get() = field.also { calls++ }
        set(value) { calls++; field = value }
    protected var guarded = 9
    private fun hidden() = ++calls
    private fun optional(x: Int = ++calls) = x
    private var opened = 0
        get() = field + 1
        set(value) { field = value + 1 }
    protected fun limited() = ++calls
    private suspend fun delayed() = ++calls
    protected suspend fun later() = ++calls

    private suspend fun aliases(first: KCallable<*>, second: KCallable<*>) {
        val args = if (first.parameters.isEmpty()) emptyArray() else arrayOf(this)
        first.isAccessible = true
        check(first !== second && first == second && first.isAccessible)
        val other = result { second.call(*args); "ok" }
        // Full 2.5 shares a grant across equal unbound references. Reflekt keeps it on the handle.
        val prefix = if (args.isEmpty()) "case " else ""
        println("${prefix}direct-alias ${first.name} " + listOf(second.isAccessible, other))
        first.isAccessible = false
    }

    suspend fun compare() {
        checkProtectedConstructor()
        fun compareIdentity(direct: KCallable<*>, bound: KCallable<*>) {
            val handle = DirectAccess::class.members.single { it.name == direct.name }
            // An untransformed library can hand the same declaration back as a Full callable.
            val reflected = (direct as CallableReference).compute()
            println("case checked-identity " + direct.name + " " + listOf(
                direct == handle, handle == direct, direct.hashCode() == handle.hashCode(),
                hashMapOf(handle to 2)[direct], hashMapOf<KCallable<*>, Int>(direct to 1)[handle],
                reflected == handle, handle == reflected, bound == handle, handle == bound,
            ))
            val alias = DirectAccess::class.members.single { it.name == direct.name }
            val sample = DirectAccess()
            handle.isAccessible = true
            val granted = try {
                listOf(handle.isAccessible, alias.isAccessible, direct.isAccessible,
                    handle.callBy(mapOf(handle.parameters.single() to sample)),
                    runCatching { alias.call(sample) }.exceptionOrNull()?.javaClass?.simpleName)
            } finally {
                handle.isAccessible = false
            }
            val revoked = runCatching { handle.call(sample) }.exceptionOrNull()?.javaClass?.simpleName
            println("checked-grant ${direct.name} " + (granted + listOf(revoked, sample.calls)))
        }
        compareIdentity(DirectAccess::hidden, this::hidden)
        compareIdentity(DirectAccess::secret, this::secret)
        aliases(DirectAccess::hidden, DirectAccess::hidden)
        aliases(this::hidden, this::hidden)
        aliases(DirectAccess::secret, DirectAccess::secret)
        aliases(this::secret, this::secret)
        aliases(DirectAccess::getName, DirectAccess::getName)
        aliases(this::getName, this::getName)
        calls = 0
        SameName().checkLabel()
        val raw = this::name
        raw.isAccessible = true
        val method = this::getName
        println("case direct-shadow " + listOf(raw.get(), raw.call(), raw.getter.call(), method.call()))
        raw.isAccessible = false
        println("case direct-inherited " + result { this::sum.callBy(emptyMap()) })
        val default = this::optional
        val writes = this::opened
        val setter = writes.setter
        val getter = writes.getter
        val trace = mutableListOf<Any?>()
        repeat(3) { step ->
            if (step > 0) {
                default.isAccessible = step == 1
                setter.isAccessible = step == 1
            }
            trace += setter.isAccessible
            trace += getter.isAccessible
            trace += result { setter.call(31) }
            trace += result { getter.call() }
            val omitted = result { default.callBy(emptyMap()) }
            if (step < 2) {
                trace += omitted
                trace += calls
            } else {
                // Full keeps its cached default stub accessible after revocation.
                println("direct-revoked " + listOf(omitted, calls))
            }
        }
        calls = 0
        println("case direct-writer $trace")
        default.isAccessible = true
        val supplied = mapOf(default.parameters.single() to 31)
        val revoked = object : Map<KParameter, Any?> by supplied {
            override fun get(key: KParameter): Any? {
                default.isAccessible = false
                return supplied[key]
            }
        }
        println("case direct-revoke " + listOf(result { default.callBy(revoked) }, default.isAccessible))
        for (reference in listOf<KCallable<*>>(
            DirectAccess::hidden, this::hidden, DirectAccess::limited, this::limited,
            DirectAccess::delayed, this::delayed, DirectAccess::later, this::later,
        )) exercise(reference)
        for (field in listOf<KMutableProperty<*>>(
            DirectAccess::secret, this::secret, DirectAccess::custom, this::custom,
            DirectAccess::guarded, this::guarded,
        )) {
            exercise(field)
            exercise(field.getter)
            exercise(field.setter)
        }
    }

    private suspend fun exercise(reference: KCallable<*>) {
        val args = reference.parameters.map { if (it.kind == KParameter.Kind.INSTANCE) this else 42 }
        val slots = reference.parameters.zip(args).toMap()
        val spread = args.toTypedArray()
        val outcomes = mutableListOf<Any?>()
        repeat(3) { step ->
            if (step > 0) reference.isAccessible = step == 1
            outcomes += reference.isAccessible
            if (!reference.isSuspend) {
                outcomes += result { reference.call(*spread) }
                outcomes += result { reference.callBy(slots) }
            }
            outcomes += result { reference.callSuspend(*spread) }
            outcomes += result { reference.callSuspendBy(slots) }
            outcomes += calls
        }
        println("case direct-access ${reference.name} ${args.size} $outcomes")
    }
}

private suspend fun result(block: suspend () -> Any?): Any? = runCatching { block() }.getOrElse {
    when {
        it is IllegalAccessException -> "denied"
        it.javaClass.name == "kotlin.reflect.full.IllegalCallableAccessException" && it.cause is IllegalAccessException -> "denied"
        else -> it.javaClass.name
    }
}

class SameName {
    private val label = "property"
    @JvmName("getLabel") fun label() = "function"
    fun checkLabel() {
        val p: KProperty0<String> = this::label
        val f: KFunction0<String> = this::label
        p.isAccessible = true
        println("case direct-kind " + listOf(p.call(), p.getter.call(), f.call()))
        p.isAccessible = false
    }
}

open class GuardedInput protected constructor(
    val a: Int = next(), val b: Int = next(),
) {
    companion object {
        var count = 0
        fun next(): Int = ++count
    }
    fun value() = a * 10 + b
}

private suspend fun checkProtectedConstructor() {
    GuardedInput.count = 0
    val ctor = GuardedInput::class.constructors.single()
    val both = ctor.parameters.zip(listOf(4, 5)).toMap()
    val omitted = mapOf(ctor.parameters.last() to 8)
    val values = listOf(
        result { ctor.callBy(emptyMap()).value() },
        result { ctor.callBy(omitted).value() },
        result { ctor.callBy(both).value() },
        result { ctor.call(4, 5).value() },
        ctor.isAccessible,
    )
    ctor.isAccessible = true
    val opened = listOf(ctor.callBy(both).value(), ctor.call(4, 5).value())
    ctor.isAccessible = false
    val closed = listOf(result { ctor.callBy(both).value() }, result { ctor.callBy(emptyMap()).value() })
    println("case protected-ctor $values $opened $closed " + GuardedInput.count)
}
