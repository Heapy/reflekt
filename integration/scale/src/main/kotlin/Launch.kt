package perf

internal fun main(args: Array<String>) {
    val start = System.nanoTime()
    val item = mirror(Class.forName(args[0])).constructors.single().call(1234) as Sample
    val elapsed = System.nanoTime() - start
    check(item.number == 1234 && item.plus() == args[1].toInt())
    println(elapsed)
}
