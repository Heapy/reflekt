package model

import kotlin.reflect.KClass

private annotation class Hidden
annotation class Visible

@Visible @Hidden
class Service

fun privateMarker(): KClass<out Annotation> = Hidden::class

object Container {
    @Retention(AnnotationRetention.BINARY)
    private annotation class Marker {
        companion object {
            init { error("Catalog creation must not initialize the annotation") }
        }
    }

    @Marker
    class Item

    fun marker(): KClass<out Annotation> = Marker::class
}
