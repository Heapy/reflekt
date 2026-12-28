package cases.staticinit

val longState = note("long")
fun longCall(x: Int = note("before"), y: Int, z: Int, w: Int) = x + y + z + w + note("body")
