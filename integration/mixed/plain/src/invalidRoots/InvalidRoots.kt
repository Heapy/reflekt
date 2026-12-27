package joint

import io.heapy.reflekt.portable.catalogOf
import kotlin.reflect.KClass

fun nested() {
    class Owner {
        inner class Member
    }
    catalogOf(Item::class, Owner.Member::class)
}

fun dynamic(input: KClass<*>) = catalogOf(input)
fun spread(input: Array<KClass<*>>) = catalogOf(*input)
