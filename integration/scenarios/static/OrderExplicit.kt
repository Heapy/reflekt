package cases.staticinit

val explicitState = note("explicit")
fun explicit(x: Int = note("before"), y: Int) = x + y + note("body")
