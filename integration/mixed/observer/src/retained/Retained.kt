package observer

import io.heapy.reflekt.portable.catalogOf
import library.Retained

fun retained() = catalogOf(Retained::class)
