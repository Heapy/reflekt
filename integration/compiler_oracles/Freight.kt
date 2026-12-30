package boundary

class Sentinel
object Reads {
    val events = mutableListOf<String>()
}

enum class Zone { EAST; init { Reads.events += "zone" } }
enum class Range { LOCAL; init { Reads.events += "range" } }
annotation class Route(val zone: Zone = Zone.EAST)
annotation class Tier(val range: Range = Range.LOCAL)

@Route class Airport
@Route open class Port
@Tier class Area
@Tier open class District

class Shipping {
    fun quote(to: Airport?) = to
    fun quote(to: Port?) = to
}

open class Store {
    fun rate(at: Area?) = at
}

class Branch : Store() {
    val rate = 3
    fun rate(at: District?) = at
}
