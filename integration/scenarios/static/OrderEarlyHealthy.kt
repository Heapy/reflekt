package cases.staticinit

val beforeReady = note("early")
fun earlyHealthy(last: Int, first: Int = note("default")) = first + last + note("body")
