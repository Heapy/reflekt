package external

// Keep the JVM constructor and getRemote() intact while changing the Kotlin declaration kind.
open class Library(remote: String = "current") {
    val current = remote
    fun getRemote() = current
}
