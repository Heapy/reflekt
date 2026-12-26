package perf

import org.jetbrains.reflekt.Reflekt
import org.jetbrains.reflekt.indexedFunction

class Target(val number: Int)
fun factory() = Reflekt.constructor<Target, (Int) -> Target>()
fun adapter() = indexedFunction(Target::class.constructors.single())
