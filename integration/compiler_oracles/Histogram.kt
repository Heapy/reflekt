package boundary

annotation class Bins(val edges: IntArray, val weights: DoubleArray)

@Bins([3, 5], [-0.0, Double.NaN])
class Histogram

private fun scale(first: Int, last: Int, zero: Double) =
    Bins(intArrayOf(first, last), doubleArrayOf(zero, Double.NaN))

fun main() {
    val bins = Histogram::class.annotations.filterIsInstance<Bins>().single()
    val matching = scale(3, 5, -0.0)
    val positive = scale(3, 5, 0.0)
    // Arrays.hashCode gives [2, 36] and [3, 5] the same hash.
    val collision = scale(2, 36, -0.0)
    val entries = hashMapOf(bins to "sample", collision to "other")
    bins.edges[1] = -1
    bins.weights[0] = 0.0
    val reads = "${bins.edges.contentToString()}|${bins.weights.contentToString()}"
    val lookup = listOf(entries[matching], entries[positive], entries[collision])
    val equal = listOf(bins == matching, matching == bins, bins == positive, bins == collision)
    val hashes = listOf(matching, collision).map { bins.hashCode() == it.hashCode() }
    val parts = listOf("edges={3, 5}", "weights={-0.0, 0.0/0.0}")
    val text = bins.toString()
    val spelling = listOf(parts, parts.reversed()).any {
        text == it.joinToString(", ", "@boundary.Bins(", ")")
    }
    println("histogram|$reads|$lookup|$equal|$hashes|$spelling")
}
