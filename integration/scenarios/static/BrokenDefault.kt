package cases.staticinit

val defaultState = breakOwner("default")
fun brokenDefault(arg: Int = note("default-argument")) = arg
