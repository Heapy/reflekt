package foreign

import kotlin.reflect.KClass

private class Secret
annotation class Hidden(val token: KClass<*> = Secret::class)
annotation class Public(val token: KClass<*> = String::class)
annotation class Layers(val fields: Array<Hidden> = [Hidden()])
