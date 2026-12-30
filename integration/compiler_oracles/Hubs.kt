package boundary

import external.*

@Published
@Via
class Depot

@Via(to = Hub(gate = "shop"), stops = [Hub(level = 5), Hub()])
class Shop

@Via(from = Hub(level = 9), to = Hub("batch", 2), stops = [])
class Batch

private fun Hub.code() = "$gate:$level:${Dispatch.current(this)}"

private fun List<Annotation>.describe(): String {
    val via = filterIsInstance<Via>().single()
    return "${via.from.code()}/${via.to.code()}/${via.stops.map { it.code() }}"
}

fun main() {
    val labels = Depot::class.annotations
    val current = Dispatch.current(labels.filterIsInstance<Published>().single())
    val shop = Shop::class.annotations.describe()
    val batch = Batch::class.annotations.describe()
    println("hubs|$current|${labels.describe()}|$shop|$batch")
}
