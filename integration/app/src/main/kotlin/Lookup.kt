package demo

import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.SmartReflekt
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.reflect.*
import kotlin.reflect.full.*
import kotlin.reflect.jvm.isAccessible

class PublicApi(var number: Int) {
    fun plus(delta: Int = 7) = number + delta
}

class LateResolution {
    suspend fun delayed() = 41
    fun <T> echo(value: T) = value
}

fun lateLookup() = LateResolution::class.members.single { it.name == "delayed" }
fun lateCall(receiver: LateResolution) =
    LateResolution::class.members.single { it.name == "echo" }.call(receiver, "OK")

class SecretApi private constructor(val value: String) {
    var count: Int = 0
        private set
    private fun read() = value
    val deferred by lazy { value.uppercase() }
}

interface SingleInput
class SingleConstructor(val label: String) : SingleInput
annotation class BottomResult
@BottomResult fun alwaysFails(): Nothing = error("stopped")
@BottomResult fun absent(): Nothing? = null

private fun verifyProjections() {
    val factory: Function1<*, SingleConstructor> = ::SingleConstructor
    val direct = Reflekt.constructor<SingleConstructor, Function1<*, SingleConstructor>>()
    val fromCatalog = Reflekt.classes().withSuperType<SingleInput>().constructors<Function1<*, SingleConstructor>>()
    check(direct == factory && fromCatalog.single() == factory)
    val anyFactory = Reflekt.constructor<SingleConstructor, Function<SingleConstructor>>()
    check(anyFactory == factory)
    val callable = Reflekt.constructor<SingleConstructor, KFunction<SingleConstructor>>()
    check(callable == factory)
    check(SmartReflekt.functions<KFunction<String>>().filter { it.name == "shout" }.resolve().single() == ::shout)
    val allFactories = Reflekt.classes().withSuperType<SingleInput>().constructors<Function<*>>()
    check(allFactories.single() == factory)
    val ambiguous = runCatching { Reflekt.constructor<Overloaded, Function<Overloaded>>() }
    check(ambiguous.exceptionOrNull() is IllegalArgumentException)
    val untyped = SmartReflekt.functions<Function<*>>().filter { it.name == "shout" }.resolve()
    check(untyped.single() == ::shout)
    val strings = SmartReflekt.functions<Function<CharSequence>>().filter { it.name == "shout" }.resolve()
    check(strings.single() == ::shout)
    check(SmartReflekt.functions<Function<Number>>().filter { it.name == "shout" }.resolve().isEmpty())
    val products = Reflekt.functions().withAnnotations<Function0<*>>(Produces::class).toList()
    check(products.single()() is Product)
    val failure: () -> String = ::alwaysFails
    val nullable: () -> String? = ::absent
    val required = Reflekt.functions().withAnnotations<() -> String>(BottomResult::class).toList()
    val optional = Reflekt.functions().withAnnotations<() -> String?>(BottomResult::class).toSet()
    val smart = SmartReflekt.functions<() -> String?>().filter { it.name in setOf("alwaysFails", "absent") }.resolve()
    check(required.single() == failure && optional == setOf(failure, nullable) && smart.toSet() == optional)
    check(optional.single { it == nullable }() == null)
    check(runCatching { required.single()() }.exceptionOrNull()?.message == "stopped")
}

interface CustomFactory<T> : () -> T
interface Manufactured
class Product : Manufactured
annotation class Produces
@Produces fun produce() = Product()

private fun verifyFunctionKinds() {
    val factory = Reflekt.constructor<Product, () -> Product>()
    check(Product::class.isInstance(factory()))
    val products = Reflekt.classes().withSuperType<Manufactured>()
    check(Product::class.isInstance(products.constructors<() -> Product>().single()()))
    check(Product::class.isInstance(Reflekt.functions().withAnnotations<() -> Product>(Produces::class).toList().single()()))

    val direct = runCatching { Reflekt.constructor<Product, CustomFactory<Product>>() }.exceptionOrNull()
    val dynamic = runCatching { typedFactory<Product, CustomFactory<Product>>() }.exceptionOrNull()
    val ctors = runCatching { products.constructors<CustomFactory<Product>>().size }
    val top = Reflekt.functions().withAnnotations<CustomFactory<Product>>(Produces::class).toList()
    var evaluations = 0
    val smart = SmartReflekt.functions<CustomFactory<Product>>().filter { evaluations++; true }.resolve()
    check(direct is IllegalArgumentException && dynamic is IllegalArgumentException &&
        ctors.getOrNull() == 0 && top.isEmpty() && smart.isEmpty() && evaluations == 0) {
        "Incompatible factory escaped: $direct, $dynamic, $ctors, ${top.size}, ${smart.size}, $evaluations"
    }
}

interface FactoryTest

class Overloaded private constructor(val label: String, val size: Int) : FactoryTest {
    constructor(label: String) : this(label, 0)
    constructor(size: Number) : this("number", size.toInt())
    fun echo(a: String) = a
    fun echo(a: Int) = a
}

private inline fun <reified T : Any, reified F : Function<T>> typedFactory(): F = Reflekt.constructor<T, F>()

fun literalMember() = PublicApi::class.members.single { it.name == "plus" }
fun dynamicMember(type: KClass<*>) = type.members.single { it.name == "plus" }
fun dynamicProperty(type: KClass<*>) = type.members.single { "number" == it.name }
fun dynamicConstructor(type: KClass<*>) = type.constructors.single()

private fun checkNames(type: KClass<*>) {
    val value = PublicApi(9)
    check((dynamicConstructor(type).call(42) as PublicApi).number == 42)
    check(runCatching { dynamicConstructor(FactoryTest::class) }.exceptionOrNull() is NoSuchElementException)
    check(runCatching { dynamicConstructor(Overloaded::class) }.exceptionOrNull() is IllegalArgumentException)
    check(literalMember().call(value, 3) == 12 && dynamicMember(type).call(value, 4) == 13)
    check(dynamicProperty(type).call(value) == 9)
    check(runCatching { type.members.single { it.name == "missing" } }.exceptionOrNull() is NoSuchElementException)
    val overloaded: KClass<*> = Overloaded::class
    check(runCatching { overloaded.members.single { it.name == "echo" } }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { Overloaded::class.members.single { it.name == "echo" } }.exceptionOrNull() is IllegalArgumentException)
    var calls = 0
    fun next(): KClass<*> { calls++; return type }
    check(next().members.single { it.name == "plus" } == literalMember() && calls == 1)
    check(next().constructors.single().call(1) is PublicApi && calls == 2)
    check(next().members.single { it.name == "plus" }.call(value, 3) == 12 && calls == 3)
    val receiver = dynamicMember(type).instanceParameter!!
    check(next().members.single { it.name == "plus" }.callBy(mapOf(receiver to value)) == 16 && calls == 4)
    check(next().members.single { it.name == "number" }.call(value) == 9 && calls == 5)
    check(runCatching { overloaded.members.single { it.name == "echo" }.call() }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { next().members.single { it.name == "missing" }.call(++calls) }
        .exceptionOrNull() is NoSuchElementException && calls == 6)
    var tested = 0
    type.members.single { tested++; it.name == "plus" }
    check(tested == type.members.size)
}

@Suppress("UNCHECKED_CAST")
fun repeatedLookup(public: KClass<PublicApi>, restricted: KClass<SecretApi>) {
    verifyFunctionKinds()
    check(lateLookup().isSuspend && lateCall(LateResolution()) == "OK")
    verifyProjections()
    val types = Reflekt.classes().withSuperType<FactoryTest>()
    val number = types.constructors<(Int) -> FactoryTest>().single()
    check((number(7) as Overloaded).size == 7)
    val text = types.constructors<(String) -> FactoryTest>().single()
    check((text("hello") as Overloaded).label == "hello")
    check(types.constructors<(String, Int) -> FactoryTest>().isEmpty())
    check(typedFactory<Overloaded, (String) -> Overloaded>()("hello").label == "hello")
    val threads = Executors.newFixedThreadPool(8)
    val start = CountDownLatch(1)
    try {
        val results = List(8) { thread ->
            threads.submit<Pair<Collection<KCallable<*>>, Collection<KFunction<PublicApi>>>> {
                start.await()
                val members = public.members
                val constructors = public.constructors
                val plus = members.single { it.name == "plus" }
                val number = members.single { it.name == "number" } as KMutableProperty1<PublicApi, Int>
                repeat(100) { index ->
                    val item = constructors.single().call(thread)
                    check(plus.call(item, index) == thread + index)
                    check(number.call(item) == thread)
                    number.setter.call(item, index)
                    check(number.call(item) == index)
                    check(item::plus.call(thread) == index + thread)
                }
                members to constructors
            }
        }
        start.countDown()
        val (members, constructors) = results.first().get()
        for (result in results) {
            val (otherMembers, otherConstructors) = result.get()
            check(otherMembers === members && otherConstructors === constructors)
        }
        checkNames(public)
        check(runCatching { (members as MutableCollection<KCallable<*>>).clear() }.isFailure)
        check(runCatching { (constructors as MutableCollection<KFunction<PublicApi>>).clear() }.isFailure)
        check(public.declaredMemberProperties.single().name == "number")
        val item = public.constructors.single().call(42)
        check(public.members.single { it.name == "plus" }.call(item, 1) == 43)
    } finally {
        threads.shutdownNow()
    }

    for (property in public.declaredMemberProperties) {
        property.isAccessible = true
        check(property.isAccessible)
        property.isAccessible = false
        check(!property.isAccessible)
    }
    val ctor = restricted.constructors.single()
    ctor.isAccessible = true
    val item = ctor.call("ok")
    val deferred = restricted.memberProperties.single { it.name == "deferred" }
    check(runCatching { deferred.getDelegate(item) }.exceptionOrNull() is IllegalAccessException)
    deferred.isAccessible = true
    val delegate = deferred.getDelegate(item) as Lazy<*>
    check(!delegate.isInitialized() && deferred.get(item) == "OK" && delegate.isInitialized())
    val independent = restricted.memberProperties.single { it.name == "deferred" }
    check(runCatching { independent.getDelegate(item) }.exceptionOrNull() is IllegalAccessException)
    deferred.isAccessible = false
    check(runCatching { deferred.getDelegate(item) }.exceptionOrNull() is IllegalAccessException)
    val read = restricted.members.single { it.name == "read" }
    read.isAccessible = true
    check(read.call(item) == "ok")
    val count = restricted.memberProperties.single { it.name == "count" } as KMutableProperty1<SecretApi, Int>
    count.isAccessible = true
    count.set(item, 1)
    check(count.get(item) == 1)
    check(runCatching { restricted.constructors.single().call("no") }.exceptionOrNull() is IllegalAccessException)
    check(runCatching { restricted.members.single { it.name == "read" }.call(item) }.exceptionOrNull() is IllegalAccessException)
    val other = restricted.memberProperties.single { it.name == "count" } as KMutableProperty1<SecretApi, Int>
    check(runCatching { other.set(item, 2) }.exceptionOrNull() is IllegalAccessException)
}
