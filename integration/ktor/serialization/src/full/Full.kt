package probe

import kotlin.reflect.KClass
import kotlin.reflect.full.*

fun <T : Any> mirror(clazz: Class<T>) = clazz.kotlin
fun <T : Any> primary(type: KClass<T>) = type.primaryConstructor

fun checkViews() {
    val type = Reply::class
    for (view in listOf(type.functions, type.memberFunctions, type.declaredMembers,
        type.declaredFunctions, type.declaredMemberFunctions)) {
        check(view.count { it.name == WRITE } == 1) { view }
    }
    check(type.staticFunctions.none { it.name == WRITE })
}
