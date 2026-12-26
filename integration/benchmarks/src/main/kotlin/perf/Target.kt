package perf

import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.indexedFunction

class Target(val number: Int)
fun factory() = Reflekt.constructor<Target, (Int) -> Target>()
fun adapter() = indexedFunction(Target::class.constructors.single())
