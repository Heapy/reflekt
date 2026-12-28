@file:JvmMultifileClass
@file:JvmName("Bundle")

import kotlin.reflect.jvm.isAccessible

private fun secret() = 42
private val item get() = 43

fun main() {
    for (fn in listOf(::secret, ::item)) {
        fun attempt(grant: Boolean) = runCatching {
            if (grant) fn.isAccessible = true
            fn.call()
        }.fold({ it }, { it.javaClass.simpleName })
        println(listOf(fn.name, attempt(false), attempt(true)))
    }
}
