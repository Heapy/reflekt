package external

import kotlin.reflect.KClass

@Target(AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.VALUE_PARAMETER)
annotation class Trace(val kind: KClass<*>)

interface Flags {
    @get:Trace(Array<Array<Long>>::class)
    val @receiver:Trace(Array<Byte>::class) Int.cleared: Unit

    @get:Trace(Array<Array<Double>>::class)
    val @receiver:Trace(Array<Float>::class) String.cleared: Unit
}
