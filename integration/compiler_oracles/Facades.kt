package boundary

import kotlinx.reflect.lite.jvm.kotlinPackage

val revision = 3

fun names(facade: String) = Class.forName("boundary.$facade").kotlinPackage.members.map { it.name }.sorted()

fun main(args: Array<String>) {
    val functions = if (args.single() == "oracle") listOf(::main, ::names, ::publicRoute)
        else io.heapy.reflekt.Reflekt.topLevelFunctions()
    val exported = functions.map { it.name }.sorted()
    println("lite.facades|" + names("FacadesKt") + "|" + names("ExportsKt") + "|" + exported)
}
