package boundary

private val events = mutableListOf<String>()

enum class Phase {
    DRAFT, DONE;

    init { events += name }
}

enum class Region {
    EAST, WEST;

    init { events += name }
}

annotation class Track(val phases: Array<Phase>)
annotation class Area(val label: String = "default", val regions: Array<Region>)

annotation class Section(
    val track: Track = Track([Phase.DRAFT]),
    val areas: Array<Area> = [Area("base", [Region.EAST])],
)

annotation class Page(
    val section: Section = Section(Track([]), [Area(regions = [])]),
)

@Page
class Article

enum class Priority {
    NORMAL, RUSH;

    init { events += name }
}

annotation class Lane(val values: Array<Priority>)
annotation class Routing(val lanes: Array<Lane> = [Lane([Priority.RUSH])])

class Parcel {
    @property:Routing([Lane([])])
    val ticket = 0
}

fun main() {
    val before = events.toList()
    val section = Article::class.annotations.filterIsInstance<Page>().single().section
    val initialized = events.sorted()
    val track = section.track
    val area = section.areas.single()
    val lanes = Parcel::ticket.annotations.filterIsInstance<Routing>().single().lanes
    val routed = events.sorted()
    println("enum.layers|$before|$initialized|" +
        "${track.phases.size}|${area.label}:${area.regions.size}|$routed|${lanes.single().values.size}")
}
