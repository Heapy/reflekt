package joint

import io.heapy.reflekt.portable.Catalog
import io.heapy.reflekt.portable.catalogOf

fun overloaded(value: String): Catalog {
    class Local
    return catalogOf(Local::class)
}
