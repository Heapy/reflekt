package cases.staticinit

val normalState = note("normal")
fun normal(x: Int = note("before"), y: Int) = x + y + note("body")
