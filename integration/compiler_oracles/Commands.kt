package boundary

import kotlin.reflect.full.declaredMemberFunctions

enum class Command {
    START, STOP;

    fun apply(active: Boolean) = when (this) {
        START -> !active
        STOP -> active
    }
}

fun help() = Command::class.declaredMemberFunctions.map { it.name }.sorted()

fun main(args: Array<String>) {
    if ("--help" in args) return println(help())
    val commands = Command.entries.filter { it.apply(false) }
    val title = Command::class.simpleName
    println("commands|$title|$commands")
}
