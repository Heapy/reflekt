package external

object State {
    val events = mutableListOf<String>()
}
annotation class Read
annotation class Write

object Presenter {
    fun describe(read: Read, write: Write): String = "initial"
}
