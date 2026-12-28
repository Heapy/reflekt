package specimen

private object FailedReceiver : Exception()
private var expected = ""
private var calls = 0
private var stamp = 0
private var throwing = false

internal fun <T> observe(receiver: T, id: String, epoch: Int): T {
    check(id == expected) { "$expected invoked $id" }
    calls++
    stamp = epoch
    if (throwing) throw FailedReceiver
    return receiver
}

internal suspend fun runSample(id: String, sample: suspend () -> Any?) {
    expected = id
    for (reject in listOf(false, true)) {
        calls = 0
        stamp = 0
        throwing = reject
        counter = 20
        val attempt = runCatching { sample() }
        val error = attempt.exceptionOrNull()
        val value = when {
            error === FailedReceiver -> "RECEIVER"
            error != null -> "ERROR " + generateSequence(error) { it.cause }.map { it.javaClass.name }.toList()
            else -> attempt.getOrNull().toString()
        }
        println("sample|$id|$reject|$stamp|$calls|$value")
    }
}
