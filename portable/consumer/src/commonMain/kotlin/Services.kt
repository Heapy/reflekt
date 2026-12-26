package sample

import org.jetbrains.reflekt.portable.catalogOf

annotation class Registered
interface Service
abstract class Base : Service
@Registered object Local : Base()
@Registered data class Greeting(val name: String = "Ada") : Base()
class Required(val text: String)

fun services() = catalogOf(Service::class, Local::class, Greeting::class, Required::class)
