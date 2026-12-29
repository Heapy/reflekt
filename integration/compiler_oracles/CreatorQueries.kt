package boundary

import kotlin.reflect.full.companionObject
import kotlin.reflect.full.createInstance
import kotlin.reflect.full.primaryConstructor

fun main() {
    val factories = listOf(
        Plain::class.createInstance().key,
        Imported::class.createInstance().key,
        Manual::class.createInstance().count,
        Published::class.createInstance().tag,
        Bound::class.createInstance().tag,
    )
    val constructors = listOf(
        Imported::class.constructors.size,
        Manual::class.constructors.size,
        Bound::class.constructors.size,
    )
    val primary = listOf(
        Imported::class.primaryConstructor?.visibility,
        Manual::class.primaryConstructor?.visibility,
    )
    val nested = Imported::class.nestedClasses.map { it.simpleName }.sortedBy { it }
    val factory = listOf(
        Imported::class.companionObject?.simpleName,
        Manual::class.companionObject?.simpleName,
        Published::class.companionObject?.simpleName,
    )
    val ambiguous = try {
        Ambiguous::class.createInstance().tag
    } catch (_: IllegalArgumentException) {
        "rejected"
    }
    println("catalog.builders|$factories|$constructors|$primary|$nested|$factory|$ambiguous")
}
