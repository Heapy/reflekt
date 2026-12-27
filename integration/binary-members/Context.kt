package frozen

import excluded.outsideMembers
import java.io.File
import java.net.URLClassLoader

private fun snapshot(): List<Boolean> {
    val overloaded = try {
        JavaChild::class.members.single { it.name == "foo" }
        false
    } catch (_: IllegalArgumentException) {
        true
    }
    return listOf(outsideMembers().any { it.name == "added" }, otherMembers().any { it.name == "added" }, overloaded)
}

fun main(args: Array<String>) {
    val (provider, revision, first) = args
    val current = List(3) { revision == "v2" }
    val thread = Thread.currentThread()
    val owner = thread.contextClassLoader
    URLClassLoader(arrayOf(File(provider).toURI().toURL()), owner).use { plugin ->
        try {
            var before = if (first == "owner") snapshot() else null
            repeat(2) {
                thread.contextClassLoader = plugin
                val live = snapshot()
                check(live == current) { "Context fallback $revision ($first) returned $live, expected $current" }
                thread.contextClassLoader = owner
                val restored = snapshot()
                if (before == null) before = restored else check(restored == before)
            }
        } finally {
            thread.contextClassLoader = owner
        }
    }
}
