package boundary

val events = mutableListOf<String>()

enum class Scale {
    LINEAR, LOG;

    init { events += name }
}

annotation class Start(val ticks: IntArray)
annotation class Axis(val scale: Scale = Scale.LOG)
annotation class End(val ticks: IntArray)
