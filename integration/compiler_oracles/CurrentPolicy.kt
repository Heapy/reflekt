package external

object Board {
    val version = "replacement"
    val events = mutableListOf<String>()
}

enum class Phase {
    START, DONE;

    init { Board.events += name }
}

enum class Region {
    EAST, WEST;

    init { Board.events += name }
}

annotation class Step(val regions: Array<Region>)
annotation class Market(val regions: Array<Region> = [Region.EAST])
annotation class Route(
    val phases: Array<Phase> = [Phase.START],
    val steps: Array<Step> = [Step([Region.EAST])],
)
