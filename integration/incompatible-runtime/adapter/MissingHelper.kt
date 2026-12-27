package adapter

import kotlin.reflect.KCallable
import kotlin.reflect.full.contextParameters

@OptIn(ExperimentalContextParameters::class)
fun contexts(callable: KCallable<*>) = callable.contextParameters
