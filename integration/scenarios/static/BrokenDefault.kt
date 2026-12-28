package cases.staticinit

val defaultState = breakOwner("default")
fun brokenDefault(arg: Int = note("default-argument")) = arg

@get:JvmName("\$reflekt\$initialize")
val named: Unit get() = error("getter")

@get:JvmName("access\$\$reflekt\$initialize_")
val namedAccess: Unit get() = error("getter-access")
