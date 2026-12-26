package regression

import io.heapy.reflekt.*
import io.heapy.reflekt.test.common.*
import kotlin.reflect.KClass
import kotlin.reflect.KFunction

private object Suite {
    private fun expect(actual: List<ReflektClass<*>>, vararg types: KClass<*>) {
        val found = actual.map { it.kClass }
        check(found.size == types.size && found.toSet() == types.toSet()) { "Expected ${types.toList()}, got $found" }
    }

    private fun functions(actual: List<Function<*>>, vararg names: String) {
        val found = actual.map { (it as KFunction<*>).name }.sorted()
        check(found == names.sorted()) { "Expected ${names.toList()}, got $found" }
    }

    @JvmStatic fun main(args: Array<String>) {
        expect(Reflekt.classes().withAnnotations<B2>().toList(), B2::class)
        expect(Reflekt.classes().withAnnotations<B2>(FirstAnnotation::class).toList(), B2::class)
        expect(Reflekt.objects().withSuperTypes(A2::class).toList(), A2::class)
        expect(Reflekt.objects().withAnnotations<A2>().toList(), A2::class)
        expect(Reflekt.objects().withAnnotations<A2>(SecondAnnotation::class).toList(), A2::class)
        expect(Reflekt.classes().withSuperType<AInterface>().toList())
        expect(Reflekt.classes().withAnnotations<BInterface>(FirstAnnotation::class).toList(), B2::class, B3::class)
        expect(Reflekt.classes().withAnnotations<BInterface>(FirstAnnotation::class, SecondAnnotation::class).toList(), B2::class, B3::class)
        expect(Reflekt.classes().withSuperType<B2>().withAnnotations<B2>().toList(), B2::class)
        expect(Reflekt.classes().withSuperType<B2>().withAnnotations<B2>(FirstAnnotation::class).toList(), B2::class)
        expect(Reflekt.classes().withSuperType<B2>().withAnnotations<B2>(MyAnnotation::class).toList())
        expect(Reflekt.classes().withSuperType<B2>().withAnnotations<B2>(FirstAnnotation::class, MyAnnotation::class).toList(), B2::class)
        expect(Reflekt.classes().withSuperType<BInterface>().withAnnotations<B2>(FirstAnnotation::class, MyAnnotation::class).toList(), B2::class)
        expect(Reflekt.classes().withSuperTypes().withAnnotations<B3>().toList(), B3::class)
        expect(Reflekt.classes().withSuperTypes(B3::class).withAnnotations<B3>().toList(), B3::class)
        expect(Reflekt.classes().withSuperTypes(B3::class).withAnnotations<B3>(MyAnnotation::class).toList())
        expect(Reflekt.classes().withSuperType<BInterface>().toList(), B1::class, B2::class, B3::class, B3.B4::class)
        expect(Reflekt.classes().withSuperTypes(B3::class).withAnnotations<B3>(FirstAnnotation::class, MyAnnotation::class).toList(), B3::class)
        expect(Reflekt.classes().withAnnotations<B1>().withSuperType<B1>().toList(), B1::class)
        expect(Reflekt.classes().withSuperTypes(BInterface::class).toList(), B1::class, B2::class, B3::class, B3.B4::class)
        expect(Reflekt.classes().withSuperTypes(B2::class).toList(), B2::class)
        expect(Reflekt.classes().withSuperType<B2>().toList(), B2::class)
        expect(Reflekt.classes().withSuperTypes().toList())
        expect(Reflekt.classes().withSuperTypes(AInterface::class, BInterface::class).toList(), B1::class, B2::class, B3::class, B3.B4::class)
        expect(Reflekt.classes().withSuperType<Any>().toList(), B1::class, B2::class, B3::class, B3.B4::class, TestFunctions::class, MyInClass::class)
        expect(Reflekt.classes().withAnnotations<BInterface>().toList(), B1::class, B2::class, B3::class, B3.B4::class)
        functions(Reflekt.functions().withAnnotations<() -> Unit>().toList(), "foo1", "foo2", "foo4")
        functions(Reflekt.functions().withAnnotations<() -> Unit>(FirstAnnotation::class).toList(), "foo1", "foo2", "foo4")
        functions(Reflekt.functions().withAnnotations<() -> Unit>(FirstAnnotation::class, SecondAnnotation::class).toList(), "foo1", "foo2", "foo4")
        functions(Reflekt.functions().withAnnotations<() -> Unit?>(FirstAnnotation::class, SecondAnnotation::class).toList(), "foo1", "foo2", "foo4")
        expect(Reflekt.objects().withSuperType<AInterface1>().toList())
        expect(Reflekt.objects().withAnnotations<AInterface>(FirstAnnotation::class).toList(), A3::class)
        expect(Reflekt.objects().withAnnotations<AInterface>(FirstAnnotation::class, SecondAnnotation::class).toList(), A2::class, A3::class)
        expect(Reflekt.objects().withSuperType<A3>().withAnnotations<A3>().toList(), A3::class)
        expect(Reflekt.objects().withSuperType<A3>().withAnnotations<A3>(FirstAnnotation::class).toList(), A3::class)
        expect(Reflekt.objects().withSuperType<A3>().withAnnotations<A3>(SecondAnnotation::class).toList())
        expect(Reflekt.objects().withSuperType<A3>().withAnnotations<A3>(FirstAnnotation::class, SecondAnnotation::class).toList(), A3::class)
        expect(Reflekt.objects().withSuperTypes().withAnnotations<A3>().toList(), A3::class)
        expect(Reflekt.objects().withSuperTypes(A3::class).withAnnotations<A3>().toList(), A3::class)
        expect(Reflekt.objects().withSuperTypes(A3::class).withAnnotations<A3>(MyAnnotation::class).toList())
        expect(Reflekt.objects().withSuperType<AInterface>().toList(), A1::class, A2::class, A3::class)
        expect(Reflekt.objects().withSuperTypes(A3::class).withAnnotations<A3>(FirstAnnotation::class, MyAnnotation::class).toList(), A3::class)
        expect(Reflekt.objects().withAnnotations<A1>().withSuperType<A1>().toList(), A1::class)
        expect(Reflekt.objects().withSuperTypes(AInterface::class).toList(), A1::class, A2::class, A3::class)
        expect(Reflekt.objects().withSuperTypes(A1::class).toList(), A1::class)
        expect(Reflekt.objects().withSuperType<A1>().toList(), A1::class)
        expect(Reflekt.objects().withSuperTypes().toList())
        expect(Reflekt.objects().withSuperTypes(AInterface::class, BInterface::class).toList(), A1::class, A2::class, A3::class, A4::class)
        expect(Reflekt.objects().withSuperType<Any>().toList(), A1::class, A2::class, A3::class, A4::class, TestFunctions.Companion::class)
        expect(Reflekt.objects().withAnnotations<AInterface>().toList(), A1::class, A2::class, A3::class)
        expect(SmartReflekt.classes<AInterface>().filter { it.isData }.resolve())
        expect(SmartReflekt.classes<BInterface>().filter { it.isData }.resolve(), B2::class)
        functions(SmartReflekt.functions<() -> Unit>().filter { it.name == "foo" }.resolve())
        functions(SmartReflekt.functions<() -> Unit>().filter { "foo" in it.name }.resolve(), "foo1", "foo2", "foo4")
        expect(SmartReflekt.objects<BInterface>().filter { it.isCompanion }.resolve())
        expect(SmartReflekt.objects<Any>().filter { it.isCompanion }.resolve(), TestFunctions.Companion::class)
    }
}
