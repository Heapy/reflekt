package cases.staticinit

val badState = breakOwner("clinit")
fun checkInvalid(x: Int) = x + note("body")
