package cases.staticinit

val wideReady = note("wide")
fun lateWide(a: Int = note("a"), b: Int = note("b"), c: Int = note("c"), d: Int = note("d"), last: Int) =
    a + b + c + d + last + note("body")
