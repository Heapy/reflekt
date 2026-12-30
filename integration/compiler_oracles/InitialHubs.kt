package external

annotation class Published
annotation class Hub(val gate: String = "old", val level: Int = 1)
annotation class Via(val from: Hub = Hub(), val to: Hub = Hub("depot"), val stops: Array<Hub> = [Hub("old")])

object Dispatch {
    fun current(hub: Hub) = hub.hashCode() == Hub(hub.gate, hub.level).hashCode()
    fun current(tag: Published) = tag.hashCode() == Published().hashCode()
}
