package boundary

class Sentinel
annotation class ByteField(val signed: Byte)
annotation class LongField(val signed: Long)

@ByteField(Byte.MIN_VALUE)
@LongField(Long.MIN_VALUE)
class Low

@ByteField(Byte.MAX_VALUE)
@LongField(Long.MAX_VALUE)
class High

private fun render(labels: List<Annotation>) = labels.map { it.toString() }.sorted()

fun main() {
    val low = render(Low::class.annotations)
    val high = render(High::class.annotations)
    println("annotation.integrals|$low|$high")
}
