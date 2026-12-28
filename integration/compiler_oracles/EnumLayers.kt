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

fun main() {
    val before = events.toList()
    val section = Article::class.annotations.filterIsInstance<Page>().single().section
    val initialized = events.sorted()
    val track = section.track
    val area = section.areas.single()
    println("enum.layers|$before|$initialized|" +
        "${track.phases.size}|${area.label}:${area.regions.size}")
}
