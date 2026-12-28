package cases.staticinit

val healthyState = note("healthy")
fun defaultThrows(arg: Int = enterBody(ExceptionInInitializerError())) = arg
