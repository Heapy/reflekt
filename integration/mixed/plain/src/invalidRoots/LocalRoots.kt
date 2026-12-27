package joint

import io.heapy.reflekt.portable.Catalog
import io.heapy.reflekt.portable.catalogOf

// Both classes otherwise acquire the same synthetic key, joint.overloaded.Local.
fun overloaded(value: Int): Catalog {
    class Local
    return catalogOf(Local::class)
}

fun filtered() {
    class Local
    catalogOf(Local::class).subtypesOf(String::class)
}
