package boundary

import io.heapy.reflekt.Reflekt
import kotlin.reflect.KClass
import kotlin.reflect.full.createInstance

private val events = mutableListOf<String>()

class Panel(val code: Int = 7)

private fun factory(): Reflekt {
    events += "factory"
    return Reflekt
}

object Toolkit {
    inline fun <reified T : Any> classOf() = read(T::class)

    fun <T : Any> read(type: KClass<T>): KClass<T> {
        events += "toolkit"
        return type
    }
}

fun main(args: Array<String>) {
    val direct = Reflekt.classOf<Panel>().createInstance().code
    val computed = factory().classOf<Panel>().createInstance().code
    val custom = Toolkit.classOf<Panel>().createInstance().code
    val shape = Reflekt.classOf<Panel>().constructors.size
    val check = Toolkit.classOf<Panel>().isFinal
    val helper = if (args.single() == "oracle") Panel() else Reflekt.createInstance<Panel>()
    println("dsl.owners|$direct:$computed:$custom|$shape:$check|${helper.code}|$events")
}
