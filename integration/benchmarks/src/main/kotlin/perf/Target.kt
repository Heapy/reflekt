package perf

import kotlinx.reflect.lite.jvm.kotlin as asLite
import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.resolution.indexedFunction

class Target(val number: Int)
fun factory() = Reflekt.constructor<Target, (Int) -> Target>()
fun adapter() = indexedFunction(Target::class.constructors.single())
fun liteAdapter() = Target::class.java.asLite.constructors.single()
