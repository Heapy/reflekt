// JVM_TARGET: 17
// IGNORE_DEXING

import kotlin.reflect.KClass

sealed class Base
data class Derived(val value: Int) : Base()
object Singleton : Base()

fun box(): String {
    var count = 0
    fun dynamic(): KClass<*> {
        count++
        return Derived::class
    }
    check(dynamic().isData && count == 1)
    check(Derived::class.isData && !Derived::class.isOpen)
    check(Base::class.isSealed && Singleton::class.objectInstance === Singleton)
    return "OK"
}
