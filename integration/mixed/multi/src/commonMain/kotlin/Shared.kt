package mixed

import io.heapy.reflekt.portable.catalogOf

class Common(val number: Int = 42)
fun shared() = catalogOf(Common::class)
