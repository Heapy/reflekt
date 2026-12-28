@file:OptIn(ExperimentalContextParameters::class)

package boundary

import kotlin.reflect.KCallable
import kotlin.reflect.full.declaredMemberExtensionProperties
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.full.declaredMembers

class Settings {
    private var secret = "local"
    var visible = "public"
        private set
    val token by lazy { "value" }
}

class Metrics {
    var String.score: Int
        get() = length
        set(value) { require(value == length) }
}

class Scoped {
    context(unit: String, scale: Int)
    private val String.weight: String get() = "${this.length * scale} $unit"
}

class Tasks {
    suspend fun load() = 2
    private fun reset() = Unit
}

enum class Axis {
    X, Y;
    private fun distance() = ordinal
}

class Container {
    inner class Action {
        private fun run() = Unit
    }
}

class Generic<T>(val item: T)

private fun names(items: Collection<KCallable<*>>) = items.map { it.name }.sorted()

fun main() {
    val inventory = listOf(
        names(Settings::class.declaredMemberProperties),
        names(Metrics::class.declaredMemberExtensionProperties),
        names(Scoped::class.declaredMembers),
        names(Tasks::class.declaredMemberFunctions),
        names(Axis::class.declaredMemberFunctions),
        names(Container.Action::class.declaredMemberFunctions),
        names(Generic::class.declaredMemberProperties),
    )
    println("bindings.inventory|$inventory")
}
