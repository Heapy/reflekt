package external

object Board {
    val version = "original"
    val events = mutableListOf<String>()
}
enum class Phase { START, DONE }
enum class Region { EAST, WEST }
annotation class Step(val regions: Array<Region>)
annotation class Market(val regions: Array<Region> = [])
annotation class Route(val phases: Array<Phase> = [], val steps: Array<Step> = [])
