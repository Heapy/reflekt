package external

annotation class Published(val stamp: String = "released")
annotation class Hub(val level: Int = 7, val gate: String = "new", val flags: Array<String> = ["live", "v2"])
annotation class Via(val stops: Array<Hub> = [Hub(gate = "road")], val to: Hub = Hub(level = 3), val from: Hub = Hub())

object Dispatch {
    fun current(hub: Hub) = hub.hashCode() == Hub(hub.level, hub.gate).hashCode()
    fun current(tag: Published) = tag.hashCode() == Published().hashCode()
}
