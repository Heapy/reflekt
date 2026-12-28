package cases.staticinit

val inlineState = breakOwner("inline")
inline fun brokenInline(arg: () -> Int) = arg()
