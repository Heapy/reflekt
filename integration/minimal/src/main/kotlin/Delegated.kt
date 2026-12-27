package minimal

import kotlin.reflect.KProperty
import kotlin.reflect.jvm.isAccessible

/** Kotlin materializes delegated property references in the host stdlib, with the plugin as owner. */
class Delegated : Runnable {
    val port by Typed()
    var enabled by Typed()

    override fun run() {
        check(port == 42)
        enabled = 7
        check(enabled == 7)
    }

    private class Typed {
        private var value = 42

        operator fun getValue(owner: Delegated, property: KProperty<*>): Int {
            check(property.returnType.classifier == Int::class)
            property.isAccessible = true
            check(property.isAccessible)
            return value
        }

        operator fun setValue(owner: Delegated, property: KProperty<*>, newValue: Int) {
            check(property.returnType.classifier == Int::class)
            value = newValue
        }
    }
}
