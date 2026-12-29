package boundary

import domain.*
import io.heapy.reflekt.portable.catalogOf
import kotlin.reflect.KClass

private fun List<KClass<*>>.names() = map { it.simpleName }

fun main(args: Array<String>) {
    if (args.single() == "oracle") {
        // Full supplies runtime annotations. The two shorter retentions come from the producer declarations.
        val read = listOf(Preview::class, Packed::class) + Read::class.annotations.map { it.annotationClass }
        val write = Write::class.annotations.map { it.annotationClass } + Preview::class
        val preview = listOf(Read::class, Write::class).names()
        val packed = listOf(Read::class, Inspect::class).names()
        println("portable.tags|${read.names()}|${write.names()}|$preview|$preview|$packed|$packed")
        return
    }

    val stored = catalogOf(Read::class, Write::class, Inspect::class, Skip::class)
    val read = stored["domain.Read"]?.annotations?.names()
    val write = stored["domain.Write"]?.annotations?.names()
    val preview = stored.annotatedWith(Preview::class).map { it.type.simpleName }
    val packed = stored.annotatedWith(Packed::class).map { it.type.simpleName }
    val selected = catalogOf(Read::class, Write::class, Inspect::class, Skip::class)
        .annotatedWith(Preview::class).map { it.type.simpleName }
    val binary = catalogOf(Read::class, Write::class, Inspect::class, Skip::class)
        .annotatedWith(Packed::class).map { it.type.simpleName }
    println("portable.tags|$read|$write|$preview|$selected|$packed|$binary")
}
