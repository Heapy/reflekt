package boundary

import java.beans.beancontext.BeanContext
import java.util.concurrent.atomic.LongAdder
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.allSupertypes

abstract class Tally : LongAdder()
interface Scope : BeanContext

private fun names(types: Collection<KType>) = types.map { (it.classifier as KClass<*>).simpleName }

fun main() {
    val direct = names(Tally::class.supertypes)
    val hidden = names(Tally::class.allSupertypes)
    val raw = names(Scope::class.allSupertypes)
    val parents = Tally::class.allSuperclasses.map { it.simpleName }
    println("parent.shapes|$direct|$hidden|$raw|$parents")
}
