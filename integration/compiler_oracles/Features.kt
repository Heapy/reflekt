package boundary

import external.Library
import external.Required
import kotlin.reflect.KClass
import kotlin.reflect.full.createInstance
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.findAnnotations

@Repeatable annotation class Feature(val id: String)
enum class Region { WEST, EAST }
annotation class Regions(val names: Array<Region> = [Region.WEST])

@Feature("edit")
@Feature("view")
class Editor

@Regions([])
class Cluster

@Regions
class Default

private fun features(type: KClass<*>) = type.findAnnotations<Feature>().map { it.id }

fun main() {
    val region = Cluster::class.annotations.filterIsInstance<Regions>().single()
    val names = Cluster::class.findAnnotation<Regions>()?.names
    val selected = Default::class.annotations.filterIsInstance<Regions>().single()
    val defaults = Library::class.createInstance().remote
    val required = try {
        Required::class.createInstance().remote
    } catch (_: IllegalArgumentException) {
        "required"
    }
    val registrations = listOf(features(Editor::class), features(Cluster::class))
    val regions = "${region.names.toList()}:${selected.names.toList()}:${region.names.contentEquals(names)}"
    println("features|$registrations|$regions|$defaults:$required")
}
