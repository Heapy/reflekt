package demo.publication

import demo.PairBoundary
import io.heapy.reflekt.index.catalog
import io.heapy.reflekt.index.indexedEntry
import kotlin.reflect.KClass

private fun annotation(type: KClass<*>): Annotation =
    checkNotNull(indexedEntry(type)).details.annotations!!.single()

enum class Stage {
    READY;

    init {
        // The JVM has entered this constructor but has not assigned Stage.READY yet.
        for (type in listOf(Scalar::class, ArrayValue::class, NestedValue::class, DefaultValue::class)) {
            val error = runCatching { annotation(type) }.exceptionOrNull()
            check(error is EnumConstantNotPresentException) { "$type resolved with $error" }
            check(error.enumType() == Stage::class.java && error.constantName() == "READY")
        }
    }
}

annotation class Flag(val value: Stage)
annotation class Flags(val values: Array<Stage>)
annotation class Wrapped(val flag: Flag)
annotation class Default(val values: Array<Stage> = [Stage.READY])

@Flag(Stage.READY) class Scalar
@Flags([Stage.READY]) class ArrayValue
@Wrapped(Flag(Stage.READY)) class NestedValue
@Default class DefaultValue

internal fun verifyPublication() {
    // The first table recursively requests its own annotation. Other tables have no outer reader.
    val scalar = annotation(Scalar::class) as Flag
    val ready = Stage.READY
    check(scalar.value === ready && annotation(Scalar::class) === scalar)
    check((annotation(ArrayValue::class) as Flags).values.single() === ready)
    check((annotation(NestedValue::class) as Wrapped).flag.value === ready)
    check((annotation(DefaultValue::class) as Default).values.single() === ready)

    // A child discovers the parent's providers again. Each scope must get independent handles.
    val type = PairBoundary::class
    val host = checkNotNull(indexedEntry(type))
    val members = host.details
    val constructors = host.constructorDetails
    val thread = Thread.currentThread()
    val previous = thread.contextClassLoader
    try {
        thread.contextClassLoader = object : ClassLoader(PairBoundary::class.java.classLoader) {}
        val child = catalog.types.getValue(type)
        check(child.details !== members && child.constructorDetails !== constructors)
    } finally {
        thread.contextClassLoader = previous
    }
    check(host.details === members && host.constructorDetails === constructors)
}
