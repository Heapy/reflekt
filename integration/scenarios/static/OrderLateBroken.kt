package cases.staticinit

val brokenReady = breakOwner("broken")
fun lateBroken(first: Int = note("default"), last: Int) = first + last + note("body")
