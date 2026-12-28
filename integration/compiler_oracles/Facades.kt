package boundary

import kotlinx.reflect.lite.jvm.kotlinPackage

val revision = 3

fun names(facade: String) = Class.forName("boundary.$facade").kotlinPackage.members.map { it.name }.sorted()

fun main() {
    println("lite.facades|" + names("FacadesKt") + "|" + names("ExportsKt"))
}
