package foreign

import io.heapy.reflekt.portable.catalogOf

fun localEntry() = catalogOf(Foreign::class).types.single()
