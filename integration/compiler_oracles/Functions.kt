package boundary

fun <T> keep(value: T): T = value

fun join(vararg parts: String): String = parts.joinToString(":")

inline fun <reified T> erasedType(): String? = T::class.qualifiedName
