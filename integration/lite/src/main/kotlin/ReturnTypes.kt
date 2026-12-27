package lite

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.reflect.lite.KCallable
import kotlinx.reflect.lite.KTypeParameter
import kotlinx.reflect.lite.jvm.kotlin as asLite

class ReturnTypes {
    fun <T> items(item: T): List<T> = listOf(item)
    fun <T : CharSequence> nested(item: T): Map<String, List<T?>> = mapOf("item" to listOf(item))
    fun stars(): List<*> = emptyList<Any?>()
}

private fun checkPublication(method: KCallable<*>) {
    val workers = Executors.newFixedThreadPool(4) { task -> Thread(task).apply { isDaemon = true } }
    try {
        fun <T : Any> readTogether(read: () -> T): T {
            val start = CountDownLatch(1)
            val requests = List(4) {
                workers.submit<T> {
                    check(start.await(5, TimeUnit.SECONDS))
                    read()
                }
            }
            start.countDown()
            val values = requests.map { it.get(5, TimeUnit.SECONDS) }
            check(values.all { it === values.first() })
            return values.first()
        }
        // A caller can hold the API object's monitor while a worker reads its metadata.
        val result = synchronized(method) { readTogether { method.returnType } }
        synchronized(result) { readTogether { result.arguments } }
        synchronized(method) { readTogether { method.parameters } }
    } finally {
        workers.shutdownNow()
        check(workers.awaitTermination(5, TimeUnit.SECONDS))
    }
}

internal fun compareReturnTypes(indexed: Boolean) {
    val type = ReturnTypes::class.java.asLite
    val items = type.members.single { it.name == "items" }
    val nested = type.members.single { it.name == "nested" }
    val stars = type.members.single { it.name == "stars" }
    if (indexed) checkPublication(items)
    var reads = 0
    fun method() = items.also { reads++ }
    val result = method().returnType
    val arguments = result.arguments
    val element = arguments.single().type!!
    val parameter = element.classifier as KTypeParameter
    val child = nested.returnType.arguments.last().type!!.arguments.single().type!!
    val star = stars.returnType.arguments.single()
    val values = listOf(parameter.name, (child.classifier as KTypeParameter).name, child.isMarkedNullable,
        star.variance, star.type, reads)
    check(values == listOf("T", "T", true, null, null, 1))
    println("lite return types $values")
    if (indexed) {
        check(items.returnType === result)
        check(result.arguments === arguments)
        check(element.classifier === parameter)
        check(runCatching { (arguments as MutableList<*>).clear() }.isFailure)
        check(items.returnType.arguments.single().type === element)
    }
}
