package boundary

import kotlin.reflect.full.*

fun main() {
    val constructors = Piece::class.constructors.map { it.visibility }.sortedBy { it.toString() }
    val primary = Piece::class.primaryConstructor?.visibility
    val nested = Piece::class.nestedClasses.mapNotNull { it.simpleName }.sorted()
    val companion = Piece::class.companionObject?.simpleName
    val properties = Piece::class.declaredMemberProperties.map { it.name }.sorted()
    val fields = Piece::class.declaredMemberExtensionProperties.map { it.name }.sorted()
    val methods = Piece::class.declaredMemberExtensionFunctions.map { it.name }.sorted()
    val hidden = Piece::class.members.single { it.name == "concealed" }.name
    val visible = Piece::class.members.single { it.name == "visible" }.name
    val created = try {
        Piece::class.createInstance().id.toString()
    } catch (_: IllegalArgumentException) {
        "ambiguous"
    }
    fun names(calls: Collection<kotlin.reflect.KCallable<*>>) = calls.map { it.name }.sorted()
    val split = listOf(
        names(Labels::class.declaredMemberProperties),
        names(Labels::class.declaredMemberExtensionProperties),
        names(Labels::class.declaredMemberExtensionFunctions),
        names(Routes::class.declaredMemberFunctions),
        names(Routes::class.declaredMemberExtensionFunctions),
        names(Routes::class.declaredMemberExtensionProperties),
    )
    val route = try {
        Routes::class.members.single { it.name == "route" }.name
    } catch (_: IllegalArgumentException) {
        "ambiguous"
    }
    println("binary.private-table|$constructors|$primary|$nested|$companion|$properties|$fields|$methods|" +
        "$hidden:$visible|$created|$split|$route")
}
