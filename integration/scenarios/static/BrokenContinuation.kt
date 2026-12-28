package cases.staticinit

val continuationState = breakOwner("continuation")
suspend fun brokenContinuation() = note("body")
