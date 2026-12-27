package lite

import kotlinx.reflect.lite.KCallable
import kotlinx.reflect.lite.KClass

fun names(items: List<KCallable<*>>) = items.map(KCallable<*>::name)
fun labels(items: List<KCallable<*>>) = items.map { it.name }
fun classes(items: List<KClass<*>>) = items.map(KClass<*>::isData)
fun flags(items: List<KClass<*>>) = items.map { it.isData }
fun keys(items: List<KCallable<*>>) = items.map(KCallable<*>::parameters)
fun slots(items: List<KCallable<*>>) = items.map { it.parameters }
