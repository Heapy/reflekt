package boundary

import kotlin.reflect.KVisibility
import kotlin.reflect.full.companionObject
import kotlin.reflect.full.companionObjectInstance
import kotlin.reflect.full.createInstance
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.full.starProjectedType

@Target(AnnotationTarget.CLASS) annotation class Label(val value: String)
@Retention(AnnotationRetention.BINARY) annotation class Internal

interface Item

@Label("live")
@Internal
class Catalog(val id: Int = 9) : Item {
    companion object Factory
    class Settings
}

class Container<T>
class Locked private constructor()

fun main() {
    val traits = listOf(
        Catalog::class.isFinal,
        Catalog::class.visibility == KVisibility.PUBLIC,
        Catalog::class.annotations.filterIsInstance<Label>().map { it.value },
        Catalog::class.companionObject == Catalog.Factory::class,
        Catalog::class.companionObjectInstance === Catalog.Factory,
        Catalog.Factory::class.objectInstance === Catalog.Factory,
        Catalog::class.starProjectedType.classifier == Catalog::class,
    )
    val relationships = listOf(
        Catalog::class.typeParameters.size,
        Container::class.typeParameters.size,
        Catalog::class.supertypes.size,
        Container::class.supertypes.size,
        Catalog::class.nestedClasses.size,
    )
    val creation = listOf(
        Catalog::class.createInstance().id,
        Catalog::class.constructors.size,
        Catalog::class.primaryConstructor != null,
        Locked::class.primaryConstructor != null,
    )
    println("class.queries|$traits|$relationships|$creation")
}
