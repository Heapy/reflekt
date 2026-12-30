package boundary

import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.resolution.indexedFunction
import kotlin.reflect.KFunction
import kotlin.reflect.KFunction1

fun main(args: Array<String>) {
    val oracle = args.single() == "oracle"
    val generic: KFunction1<String, String> = ::duplicate
    val entries = if (oracle) listOf(::compose, ::copies, generic, ::queue, ::unlisted) else Reflekt.topLevelFunctions()
    val typed = if (oracle) entries.filter { fn ->
        !fn.isSuspend && fn.typeParameters.isEmpty() && fn.annotations.any { it is Printable }
    } else Reflekt.functions().withAnnotations<KFunction<*>>(Printable::class).toList()
    val text = if (oracle) listOf(::compose)
        else Reflekt.functions().withAnnotations<(String) -> String>(Printable::class).toList()
    val objects = if (oracle) listOf(Cover)
        else Reflekt.objects().withAnnotations<Document>(Printable::class).toList().map { it.objectInstance }
    fun shape(name: String?, data: Boolean, open: Boolean, methods: Collection<KFunction<*>>): String {
        val parameters = methods.flatMap { if (oracle) it.parameters else indexedFunction(it).parameters }.map { "${it.name}:${it.isOptional}" }.sorted()
        return "$name:$data:$open:$parameters"
    }
    val classes = if (oracle) listOf(Sheet::class, Bundle::class).map {
        shape(it.simpleName, it.isData, it.isOpen, it.constructors)
    } else Reflekt.classes().withAnnotations<Document>(Printable::class).toList().map {
        shape(it.simpleName, it.isData, it.isOpen, it.constructors)
    }
    println("print|${entries.map { it.name }.sorted()}|${typed.map { it.name }.sorted()}|" +
        "${text.map { it("ok") }}|${objects.map { it === Cover }}|${classes.sorted()}")
}
