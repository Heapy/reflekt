package sample

import io.heapy.reflekt.portable.catalogOf

annotation class Registered
interface Service
abstract class Base : Service
@Registered object Local : Base()
@Registered data class Greeting(val name: String = "Ada") : Base()
class Required(val text: String)

fun services() = catalogOf(Service::class, Local::class, Greeting::class, Required::class)

fun selectedServices() =
    catalogOf(Service::class, Local::class, Greeting::class, Required::class, Local::class).subtypesOf(Service::class)

fun selectedByAnnotation() =
    catalogOf(Service::class, Local::class, Greeting::class, Required::class).annotatedWith(Registered::class)
