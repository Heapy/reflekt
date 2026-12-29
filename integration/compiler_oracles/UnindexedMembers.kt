package boundary

import kotlin.reflect.KCallable
import kotlin.reflect.full.declaredMemberExtensionProperties
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.full.memberProperties

class Sentinel

class Account(val id: Int, var balance: Int) {
    val String.label get() = "$this:$id"
    fun debit() = --balance
    fun debit(amount: Int) = balance - amount
}

class Envelope(val title: String) {
    constructor(size: Int) : this(size.toString())
}

class Notes {
    val revision by lazy { 12 }
}

class Limited {
    var published = false
        private set
}

private fun names(items: Collection<KCallable<*>>) = items.map { it.name }.sorted()

fun main() {
    val fields = names(Account::class.declaredMemberProperties)
    val extensions = names(Account::class.declaredMemberExtensionProperties)
    val methods = names(Account::class.declaredMemberFunctions)
    val constructors = names(Envelope::class.constructors)
    val unique = Account::class.constructors.single().name
    val delegated = names(Notes::class.memberProperties)
    val restricted = names(Limited::class.memberProperties)
    println("account.members|$fields|$extensions|$methods|$constructors|$unique|$delegated|$restricted")
}
