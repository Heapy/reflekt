package shared

interface Handler { fun handle(): String }
annotation class Registered
@Registered object Remote : Handler { override fun handle() = "remote" }
@Registered fun decorate(value: String): String = "[$value]"
