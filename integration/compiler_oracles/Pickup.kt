package boundary

class Sentinel
object Log {
    val events = mutableListOf<String>()
}

enum class Plan { AM; init { Log.events += "route" } }
enum class Mode { VAN; init { Log.events += "pickup" } }
enum class Season { COLD; init { Log.events += "extra" } }
enum class UnitType { LOCKER; init { Log.events += "locker" } }

annotation class Window(val plan: Plan)
annotation class Vehicle(val mode: Mode)
annotation class Spare(val season: Season)
annotation class Type(val unit: UnitType)

@Window(Plan.AM) open class Service
@Vehicle(Mode.VAN) open class Provider

class Pickup {
    private class Zone : Service()
    companion object Desk : Provider()
    @Spare(Season.COLD) class Archive
}

class Cabinet {
    @Type(UnitType.LOCKER) private class Door
}
