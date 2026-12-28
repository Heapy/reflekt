package boundary

private annotation class Hook

open class Actions { @Hook fun route(@Hook n: Int) = n }
open class Fields { @get:Hook val id = 1 }

// These private omissions affect the owner. Its own inheritable rows are still complete.
open class Included {
    @Hook fun run() = 0
    @get:Hook val count = 1
    private inline fun <reified T> probe(value: Any) = value is T
    private val String.extra get() = 1
}
