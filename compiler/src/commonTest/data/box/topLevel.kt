// JVM_TARGET: 17
// IGNORE_DEXING

fun String.join(other: String) = this + other
fun box() = "O".join("K")
