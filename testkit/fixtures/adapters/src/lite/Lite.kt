package consumer

import kotlinx.reflect.lite.full.primaryConstructor
import kotlinx.reflect.lite.jvm.kotlin as asLite

fun liteInvocation(type: Class<Item>): Boolean {
    val indexed = type.asLite
    check(indexed.javaClass.name.startsWith("io.heapy.reflekt.lite."))
    return indexed.primaryConstructor!!.callBy(emptyMap()).number == 7
}
