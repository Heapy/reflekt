package boundary

import external.Library
import external.Marker
import external.Required
import io.heapy.reflekt.Reflekt
import kotlin.reflect.KClass
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.allSupertypes
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.safeCast

class Sentinel
object Token
class Joined(val local: Int) : Library(), Marker
interface Direction<T>
open class Base<T> : Direction<List<T>>
class End : Base<Int>()

fun main(args: Array<String>) {
    val oracle = args.single() == "oracle"
    val local: (Int) -> Joined = if (oracle) ::Joined else Reflekt.constructor<Joined, (Int) -> Joined>()
    val binary: (String) -> Required = if (oracle) ::Required else Reflekt.constructor<Required, (String) -> Required>()
    val token = if (oracle) Joined::class else Reflekt.classOf<Joined>()
    val singleton = Token::class.objectInstance === Token
    val parents = Joined::class.allSuperclasses.mapNotNull { it.simpleName }.sorted()
    val generic = End::class.allSupertypes.filter { it.classifier == Direction::class }.map {
        val list = it.arguments.single().type!!
        val argument = list.arguments.single().type!!.classifier as KClass<*>
        "${(list.classifier as KClass<*>).simpleName}<${argument.simpleName}>"
    }
    val names = Joined::class.memberProperties.map { it.name }.sorted()
    val inherited = Joined::class.members.single { it.name == "remote" }.name
    var calls = 0
    fun next(value: Any?): Any? {
        calls++
        return value
    }
    val right = Joined::class.safeCast(next(local(9)))
    val wrong = Joined::class.safeCast(next(binary("key")))
    val accepted = Joined::class.isInstance(next(right))
    val rejected = Joined::class.isInstance(next(null))
    println("binary.links|$parents|$generic|$names|$inherited|${token == Joined::class}:$singleton|" +
        "${right?.local}:${wrong == null}:$accepted:$rejected:$calls|${binary("id").remote}")
}
