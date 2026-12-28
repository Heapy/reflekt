package cases.staticinit

val afterReady = note("healthy")
fun lateHealthy(first: Int = note("default"), last: Int) = first + last + note("body")
