package perf

import io.heapy.reflekt.Reflekt

annotation class Service

internal fun annotated() = Reflekt.annotatedWith(Service::class)
internal fun implementations() = Reflekt.subtypesOf(Endpoint::class)
