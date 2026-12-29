package boundary

import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.mutable
import io.heapy.reflekt.suspending
import kotlin.reflect.*
import kotlin.reflect.full.*

// The same unmodified reader consumes the plain declarations and each generated provider.
private fun scan(): List<List<KCallable<*>>> {
    val rows = Controller::class.declaredMembers
    val functions = rows.filterIsInstance<KFunction<*>>()
    val fields = rows.filterIsInstance<KProperty<*>>()
    val endpoint = rows.filter { row -> row.annotations.any { it.annotationClass.hasAnnotation<Endpoint>() } }
    return listOf(
        functions, fields,
        functions.filter { it.hasAnnotation<Route>() }, fields.filter { it.hasAnnotation<Route>() },
        endpoint, rows.filter { it.hasAnnotation<Draft>() },
        fields.filterIsInstance<KMutableProperty<*>>(), functions.filter { it.isSuspend },
        functions.filter { it.name == "render" && it.valueParameters.map { p -> p.type } == listOf(typeOf<Int>()) },
        fields.filter { it.returnType == typeOf<String?>() },
    )
}

private fun discover(): List<List<KCallable<*>>> {
    val functions = Reflekt.methods().declaredIn(Controller::class)
    val fields = Reflekt.properties().declaredIn(Controller::class)
    return listOf(
        functions.toList(), fields.toList(),
        functions.withAnnotation<Route>().toList(), fields.withAnnotation<Route>().toList(),
        functions.withMetaAnnotation<Endpoint>().toList() + fields.withMetaAnnotation<Endpoint>().toList(),
        functions.withAnnotation<Draft>().toList() + fields.withAnnotation<Draft>().toList(),
        fields.mutable().toList(), functions.suspending().toList(),
        functions.named("render").withParameters(typeOf<Int>()).toList(),
        fields.returning<String?>().toList(),
    )
}

fun main(args: Array<String>) {
    val groups = if (args.single() == "oracle") scan() else discover()
    println("routes.registry|" + groups.joinToString("|") { group -> group.map { it.name }.sorted().toString() })
}
