package cases.staticinit

val namedState = note("named")
fun namedCall(x: Int, y: Int) = x + y + note("body")
