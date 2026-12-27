package external

import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.index.indexedEntry

class ForeignEndpoint {
    @foreign.Remote fun remote() = "remote"
    @foreign.Local fun remote(value: String) = value
    @foreign.Remote @demo.Get fun both() = "both"
    @foreign.Local fun unrelated() = Unit
    @foreign.Hidden fun hidden() = Unit
    @foreign.Remote val property = 42
}

class JavaEndpoint {
    @foreign.JavaRoute private fun outside() = Unit
}

fun checkMetaAnnotations() {
    check(indexedEntry(foreign.Remote::class) == null)
    val methods = Reflekt.methods().declaredIn(ForeignEndpoint::class)
    val properties = Reflekt.properties().declaredIn(ForeignEndpoint::class)
    val expected = listOf("both", "remote")
    check(methods.withAnnotation<foreign.Remote>().toList().map { it.name }.sorted() == expected)
    check(methods.withAnnotation<foreign.Hidden>().toList().isEmpty())
    // An indexed match must win even if another annotation on this method is external.
    check(methods.named("both").withMetaAnnotation<demo.Route>().toList().single().name == "both")
    val visited = mutableListOf<String>()
    val matches = methods.filter { visited.add(it.name) }.withMetaAnnotation<foreign.Route>().toList()
    check(visited == methods.toList().map { it.name })
    check(matches.map { it.name }.sorted() == expected)
    check(methods.withMetaAnnotation<foreign.BinaryRoute>().toList().map { it.name }.sorted() == expected)
    check(properties.withMetaAnnotation<foreign.Route>().toList().single().name == "property")

    val toggled = methods.withMetaAnnotation<foreign.Toggle>().toList().map { it.name }.sorted()
    println("markers=${toggled.joinToString(",")}")

    // Reading a marker name requires no Java annotation proxy or kotlin-reflect.
    val java = Reflekt.methods().declaredIn(JavaEndpoint::class)
    check(java.withAnnotation<foreign.JavaRoute>().toList().single().name == "outside")
    check(java.withAnnotation<foreign.Remote>().toList().isEmpty())
    check(java.withMetaAnnotation<foreign.Route>().toList().single().name == "outside")
}
