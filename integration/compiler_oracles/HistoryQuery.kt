package query

import kotlin.reflect.full.memberFunctions
import sample.IndexedLeaf
import sample.LiteralLeaf

fun main() {
    val literal = LiteralLeaf::class.memberFunctions
    val indexed = IndexedLeaf::class.memberFunctions
    val result = indexed.singleOrNull { it.name == "current" }?.call(IndexedLeaf())
    val names = listOf(literal.map { it.name }.sorted(), indexed.map { it.name }.sorted(), result)
    println("history|${canary()}|${names.joinToString("/")}")
}
