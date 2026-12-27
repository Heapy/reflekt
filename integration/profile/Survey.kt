package perf

// Every engine uses this source. Only mirror's API alias changes.
internal fun inspect(type: Class<*>, width: Int): Long {
    val start = System.nanoTime()
    val view = mirror(type)
    val instance = view.constructors.single().call(42)
    val members = view.members
    val method = members.single { it.name == "plus" }
    val result = method.call(instance, 3)
    val elapsed = System.nanoTime() - start
    check(result == 45)
    check(members.count { it.name.startsWith("extra") } == width - 1)
    return elapsed
}
