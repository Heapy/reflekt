package relations

import kotlin.reflect.full.isSubtypeOf
import kotlin.reflect.full.isSupertypeOf

fun main(args: Array<String>) = matrix(args) { source, target ->
    val answer = source.isSubtypeOf(target)
    check(target.isSupertypeOf(source) == answer)
    answer
}
