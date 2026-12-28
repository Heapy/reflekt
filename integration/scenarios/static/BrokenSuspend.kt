package cases.staticinit

val suspendState = breakOwner("suspend")
suspend fun brokenSuspend() = 0
