package links

import io.heapy.reflekt.index.*
import java.util.ServiceLoader

fun main(args: Array<String>) {
    val index = lookup
    val order = listOf(Aa::class, Shadow::class, Optional::class, BB::class, After::class, Neighbor::class)
    if (args.singleOrNull() == "cold") {
        check(index.all.types.keys.toList() == order)
        check(registrations == listOf(1, 2, 3, 4))
        check(index.entry(Shadow::class)?.annotations == listOf("last"))
        check(index.entry(Optional::class)?.annotations == listOf("first"))
        println("directory links cold OK")
        return
    }

    val present = args.singleOrNull() == "present"
    check(index.find("links.unknown") == null && registrations.isEmpty())
    val shadow = checkNotNull(index.entry(Shadow::class))
    check(shadow.annotations == listOf("last")) { "Wrong shadow winner ${shadow.annotations}" }
    check(registrations == listOf(3))
    val optional = checkNotNull(index.entry(Optional::class))
    val fallback = if (present) "foreign.Base" else "first"
    check(optional.annotations == listOf(fallback)) { "Wrong optional winner ${optional.annotations}" }
    check(registrations == if (present) listOf(3) else listOf(3, 1))

    check("links.Aa".hashCode() == "links.BB".hashCode())
    check(index.find("links.BB") == BB::class)
    check(index.find("links.Aa") == Aa::class)
    check(index.find("links.After") == After::class)
    check(registrations == if (present) listOf(3, 2, 1) else listOf(3, 1, 2))
    val all = index.all
    check(all.types.keys.toList() == order)
    check(all.types[Shadow::class] === shadow)
    check(all.types[Optional::class] === optional)
    check(index.entry(Shadow::class) === shadow && index.entry(Optional::class) === optional)
    check(registrations == if (present) listOf(3, 2, 1, 4) else listOf(3, 1, 2, 4))

    val directories = ServiceLoader.load(ReflektIndex::class.java).map { (it as ReflektDirectory).size }
    check(directories == listOf(2, 2)) { "Unexpected directory packing $directories" }
    println("directory links $fallback OK")
}
