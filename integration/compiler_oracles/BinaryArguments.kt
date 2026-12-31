package boundary

fun main() {
    val result = query.binaryArguments()
    // The shared query reports nine sibling-receiver calls, the final value and write count,
    // then three erased arguments. A successful call can expose a missing check. A new
    // exception at any position must fail this run, even if the query caught it.
    val calls = result.substringAfter(" / ").substringBefore(" / ").split(", ")
    check(calls.size == 14)
    calls.forEachIndexed { index, value ->
        when (value) {
            "wrong" -> check(index < 9)
            "cast" -> check(index >= 11)
            "null" -> error("Unexpected null receiver")
        }
    }
    println("binary.arguments|$result")
}
