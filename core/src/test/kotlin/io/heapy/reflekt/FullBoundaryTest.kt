package io.heapy.reflekt

import io.heapy.reflekt.access.*
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import java.lang.module.ModuleFinder
import java.net.URLClassLoader
import java.nio.file.Path
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.FunctionReference
import kotlin.jvm.internal.TypeReference
import kotlin.reflect.*
import kotlin.test.*

class FullBoundaryTest {
    @Test fun bindNativeSingletonArgumentsAndRespectOtherMapLookups() = withFull(Singletons::class.java)
    @Test fun shareKeysForBoundMethodsAndBothAccessors() = withFull(Keys::class.java)
    @Test fun preserveNativeClassNamesAndTypeFactories() = withFull(Types::class.java)
    @Test fun exposeTheSameMarkedTypesAsTheNativeDeclaration() = withFull(Marked::class.java)
    @Test fun declaredBoundsResistElementReplacementWithFull() = withFull(Bounds::class.java)
    @Test fun declaredBoundsResistElementReplacementOnTheModulePath() = withFull(Bounds::class.java, modular = true)
    @Test fun declaredBoundsResistElementReplacementWithStdlib() = Bounds().run()

    class Constrained<T> where T : CharSequence, T : java.io.Serializable {
        fun <R> keep(value: R): R where R : CharSequence, R : java.io.Serializable = value
    }

    class Bounds : Runnable {
        override fun run() {
            val key: KFunction2<Constrained<String>, String, String> = Constrained<String>::keep
            val first = typeOf<CharSequence>()
            val second = typeOf<java.io.Serializable>()
            val table = buildMetadata {
                declare(Constrained::class, "T", KVariance.INVARIANT)
                declare(key, "R", KVariance.INVARIANT)
                bounds(0, first, second)
                bounds(1, first, second)
                val value = parameterType(1, false)
                addPlain(key, FUNCTION_PUBLIC, value, typeOf<Constrained<*>>(), value) { it[1] }
                plainParameter(null, PARAMETER_INSTANCE)
                plainParameter("value", PARAMETER_VALUE)
            }
            val method = table.functions.getValue(key)
            val owner = checkNotNull(table.typeParameters).single()
            val parameter = method.typeParameters.single()
            for (variable in listOf(owner, parameter)) {
                if (Unit::class.java.module.isNamed) check(variable.javaClass.module.name == "kotlin.reflect")
                val bounds = variable.upperBounds
                try {
                    (bounds as MutableList<KType>)[0] = typeOf<Int>()
                    error("Changed ${variable.name} bounds. Full installed = $fullReferences")
                } catch (_: UnsupportedOperationException) {
                    check(variable.upperBounds == listOf(first, second))
                }
            }
            check(method.typeParameters.single().upperBounds.first() == first)
            check(table.typeParameters.single().upperBounds.first() == first)
        }
    }

    private fun withFull(probe: Class<out Runnable>, modular: Boolean = false) {
        assertFalse(fullReferences)
        val full = requireNotNull(javaClass.getResource("/isolated/kotlin-reflect.jar"))
        val stdlib = Unit::class.java.protectionDomain.codeSource.location
        val roots = listOf(probe, MetadataBuilder::class.java, Class.forName("io.heapy.reflekt.access.FunctionHandle"))
            .map { it.protectionDomain.codeSource.location }.distinct()
        val platform = ClassLoader.getPlatformClassLoader()
        val parent = if (modular) {
            val boot = ModuleLayer.boot()
            val finder = ModuleFinder.of(Path.of(stdlib.toURI()), Path.of(full.toURI()))
            val modules = boot.configuration().resolve(finder, ModuleFinder.of(), setOf("kotlin.reflect"))
            boot.defineModulesWithOneLoader(modules, platform).findLoader("kotlin.reflect")
        } else platform
        val path = if (modular) roots else roots + stdlib + full
        URLClassLoader(path.toTypedArray(), parent).use { loader ->
            assertEquals(modular, loader.loadClass("kotlin.Unit").module.isNamed)
            (loader.loadClass(probe.name).getDeclaredConstructor().newInstance() as Runnable).run()
        }
        assertFalse(fullReferences)
    }

    annotation class Input(val value: String)

    class Row(@setparam:Input("write") var text: String) {
        fun append(value: String) = text + value
        private fun hidden() = text

        companion object { val secret = Row::hidden }
    }

    class Singletons : Runnable {
        class Target {
            fun format(suffix: String = "!") = "ok$suffix"
        }

        override fun run() {
            val key = sharedFunctionReference(Target::class, "format", "format(Ljava/lang/String;)Ljava/lang/String;", 2)
            val fn = buildMetadata {
                addPlain(key, FUNCTION_DECLARED, typeOf<String>(), typeOf<Target>(), typeOf<String>()) {
                    val target = it[0] as Target
                    if (isOmitted(it[1])) target.format() else target.format(it[1] as String)
                }
                plainParameter(null, PARAMETER_INSTANCE)
                plainParameter("suffix", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            }.linkShared().functions.getValue(key)
            val (owner, suffix) = fn.parameters
            val row = Target()
            val native = Target::format.parameters.first()
            check(owner == native)
            check(fn.callBy(mapOf(owner to row)) == "ok!")
            check(fn.callBy(mapOf(native to row)) == "ok!")
            check(runCatching { fn.callBy(mapOf(suffix to "?")) }.exceptionOrNull() is IllegalArgumentException)
            val foreign = Row::append.parameters.first()
            check(runCatching { fn.callBy(mapOf(foreign to row)) }.exceptionOrNull() is IllegalArgumentException)
            val expected = runCatching { fn.callBy(linkedMapOf(owner to null)) }.exceptionOrNull()
            val actual = runCatching { fn.callBy(mapOf(owner to null)) }.exceptionOrNull()
            check(expected != null && actual?.javaClass == expected.javaClass)
            val lookups = mutableListOf<String>()
            val custom = object : Map<KParameter, Any?> by mapOf(owner to row) {
                override val entries: Set<Map.Entry<KParameter, Any?>> get() = error("Unexpected iteration")
                override fun containsKey(key: KParameter) = (key === owner).also { lookups += "has ${key.index}" }
                override fun get(key: KParameter) = row.also { lookups += "get ${key.index}" }
            }
            check(fn.callBy(custom) == "ok!")
            check(lookups == listOf("has 0", "get 0", "has 1"))
        }
    }

    class Keys : Runnable {
        override fun run() {
            check(fullReferences)
            val ref = Row::append
            val property = Row::text
            val table = buildMetadata {
                add(ref, typeOf<(Row, String) -> String>(), FUNCTION_PUBLIC, emptyList()) {
                    (it[0] as Row).append(it[1] as String)
                }
                plainParameter(null, PARAMETER_INSTANCE)
                plainParameter("value", PARAMETER_VALUE)
                add(property, typeOf<(Row) -> String>(), FUNCTION_PUBLIC, emptyList()) { (it[0] as Row).text }
                plainParameter(null, PARAMETER_INSTANCE)
                add(property, typeOf<(Row, String) -> Unit>(), FUNCTION_SETTER or FUNCTION_SETTER_METHOD, emptyList()) {
                    (it[0] as Row).text = it[1] as String
                }
                plainParameter(null, PARAMETER_INSTANCE)
                parameter("value", PARAMETER_VALUE, listOf(Input("write")))
                add(Row.secret, typeOf<(Row) -> String>(), FUNCTION_PRIVATE, emptyList()) { (it[0] as Row).text }
                plainParameter(null, PARAMETER_INSTANCE)
            }
            val row = Row("a")
            val method = table.functions.getValue(ref)
            val keys = method.parameters
            check(keys === method.parameters && keys == ref.parameters && keys !== method.slots)
            check(ref.callBy(mapOf(keys.first() to row, keys.last() to "b")) == "ab")
            check(method.callBy(mapOf(ref.parameters.first() to row, ref.parameters.last() to "c")) == "ac")
            val native = row::append
            val bound = BoundFunction(method, row, null, row, null, native as CallableReference)
            check(bound.parameters == native.parameters)
            check(bound.callBy(mapOf(native.parameters.single() to "d")) == "ad")
            check(native.callBy(mapOf(bound.parameters.single() to "e")) == "ae")

            val getter = ParameterKeys.getter(property, table.functions.getValue(property).slots)
            check(getter == property.getter.parameters)
            check(property.getter.callBy(mapOf(getter.single() to row)) == "a")
            val setter = table.setters.getValue(property)
            check(setter.parameters == property.setter.parameters)
            property.setter.callBy(mapOf(setter.parameters.first() to row, setter.parameters.last() to "f"))
            check(row.text == "f")
            val input = ParameterMetadata(1, "value", typeOf<Any>(), PARAMETER_VALUE or PARAMETER_MARKED_TYPE,
                null, property, true)
            check(input.annotations == listOf(Input("write")) && input.type == typeOf<String>())

            val handle = table.expose(Row.secret)
            check(handle is FunctionReference && handle !== Row.secret)
            check(handle.visibility == KVisibility.PRIVATE && hasAccessGrant(handle))
            check(declarationReference(handle) == Row.secret)
            check(handle.parameters == Row.secret.parameters)
        }
    }

    class Types : Runnable {
        override fun run() {
            check(fullReferences)
            val local = object {}
            for (type in listOf(Row::class, MetadataBuilder::class, String::class, Int::class,
                Array<String>::class, local::class)) {
                check(type.isPlatformClass() && type.qualifiedIndexName() == type.qualifiedName)
            }
            val foreign = object : KClass<Row> by Row::class { override val qualifiedName = "custom.Row" }
            check(!foreign.isPlatformClass() && foreign.qualifiedIndexName() == "custom.Row")
            for (type in listOf(typeOf<List<Int>>(), typeOf<Pair<Long, String>>(), typeOf<Triple<Int, *, *>>(),
                typeOf<Map<String, Int>?>(), typeOf<String>())) {
                val built = requireNotNull(type.classifier).token(type.arguments, type.isMarkedNullable)
                check(built == type && type == built && built.hashCode() == type.hashCode())
            }
            check(typeOf<List<Int>>().asMutable() == typeOf<MutableList<Int>>())
            val base = typeOf<List<Int>>()
            check(declaredParent(Row::class) { base } === base)
        }
    }

    open class Parent<T>
    class Box<T> : Parent<String.() -> Int>() {
        fun relay(value: T & Any): List<T & Any> = listOf(value)
    }

    class Marked : Runnable {
        override fun run() {
            check(fullReferences)
            val owner = Box::class
            val ref = Box<String>::relay
            val builder = MetadataBuilder()
            val parent = declaredParent(owner) { typeOf<Parent<(String) -> Int>>() }
            check(parent == owner.supertypes.single())
            check(parent.arguments.single().type!!.annotations.single() is ExtensionFunctionType)
            val type = owner.typeParameters.single()
            val generic = TypeReference(type, emptyList(), false)
            val marked = DefinitelyNotNull(generic)
            val result = TypeReference(List::class, listOf(KTypeProjection.invariant(marked)), false)
            val shape = TypeReference(Function2::class,
                listOf(typeOf<Box<String>>(), marked, result).map(KTypeProjection::invariant), false)
            builder.add(ref, shape, FUNCTION_PUBLIC or FUNCTION_FINAL, emptyList()) { listOf(it[1]) }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            builder.plainParameter("value", PARAMETER_VALUE or PARAMETER_MARKED_TYPE)
            val fn = builder.build().functions.getValue(ref)
            check(fn.isFinal && fn.hasMarkedReturn)
            check(fn.parameters == ref.parameters)
            check(fn.slots.last().type == ref.parameters.last().type)
            check(fn.returnType == ref.returnType && fn.returnType !== result)
            check(fn.returnType.arguments.single().type == fn.parameters.last().type)
            check(fn.call(Box<String>(), "ok") == listOf("ok"))
        }
    }
}
