package foreign

import kotlin.reflect.KClass

// The JVM class for Secret is public. Kotlin still hides the enclosing declaration from consumers.
private class Vault { class Secret }
annotation class Hidden(val token: KClass<*> = Vault.Secret::class)
annotation class Public(val token: KClass<*> = String::class)
annotation class Layers(val fields: Array<Hidden> = [Hidden()])
