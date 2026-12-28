package demo

import io.heapy.reflekt.Reflekt
import java.lang.reflect.InvocationTargetException

private val bodyFailure = IllegalStateException("constructor")
private val defaultFailure = IllegalArgumentException("default")
private var defaults = 0
private var bodies = 0

private fun failingDefault(): Int {
    defaults++
    throw defaultFailure
}

interface FactoryService
class FactoryBoundary(val id: Int = failingDefault()) : FactoryService {
    init {
        bodies++
        if (id < 0) throw bodyFailure
    }
}
class FactoryHidden private constructor()

interface WideService
class WideServiceImpl(
    a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int, i: Int, j: Int, k: Int, l: Int,
    m: Int, n: Int, o: Int, p: Int, q: Int, r: Int, s: Int, t: Int, u: Int, v: Int, w: Int,
) : WideService {
    init {
        check(intArrayOf(a, b, c, d, e, f, g, h, i, j, k, l, m, n, o, p, q, r, s, t, u, v, w).contentEquals(IntArray(23) { it + 1 }))
        bodies++
        throw bodyFailure
    }
}

private typealias WideFactory = (
    Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int,
) -> WideServiceImpl

private fun wideFailure(factory: WideFactory): Throwable {
    bodies = 0
    val failure = runCatching {
        factory(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23)
    }.exceptionOrNull()
    check(bodies == 1)
    return checkNotNull(failure)
}

private inline fun <reified T : Any> genericFactory() = Reflekt.constructor<T, (Int) -> T>()

private class Both : () -> Int, (Int) -> Int {
    override fun invoke() = error("wrong overload")
    override fun invoke(p: Int) = p + 1
}
class Worker(val job: (Int) -> Int)

internal fun verifyFactoryBoundary() {
    val worker = Reflekt.constructor<Worker, ((Int) -> Int) -> Worker>()
    check(worker(Both()).job(7) == 8)

    defaults = 0
    bodies = 0
    val direct: (Int) -> FactoryBoundary = ::FactoryBoundary
    check(runCatching { direct(-1) }.exceptionOrNull() === bodyFailure)
    check(bodies == 1 && defaults == 0)
    val factories = listOf(
        Reflekt.constructor<FactoryBoundary, (Int) -> FactoryBoundary>(),
        genericFactory<FactoryBoundary>(),
        Reflekt.classes().withSuperType<FactoryService>().constructors<(Int) -> FactoryBoundary>().single(),
    )
    for (factory in factories) {
        bodies = 0
        check(factory(42).id == 42)
        val error = runCatching { factory(-1) }.exceptionOrNull()
        check(error is InvocationTargetException && error.cause === bodyFailure)
        check(bodies == 2 && defaults == 0)
    }
    val missing = runCatching { Reflekt.constructor<FactoryHidden, () -> FactoryHidden>() }
    check(missing.exceptionOrNull() is IllegalArgumentException)
    bodies = 0
    val default = runCatching { FactoryBoundary::class.constructors.single().callBy(emptyMap()) }.exceptionOrNull()
    check(default is InvocationTargetException && default.cause === defaultFailure && defaults == 1 && bodies == 0)

    check(wideFailure(::WideServiceImpl) === bodyFailure)
    val wide = Reflekt.constructor<WideServiceImpl, WideFactory>()
    val indexed = Reflekt.classes().withSuperType<WideService>().constructors<WideFactory>().single()
    for (factory in listOf(wide, indexed)) {
        val error = wideFailure(factory)
        check(error is InvocationTargetException && error.cause === bodyFailure)
    }
}
