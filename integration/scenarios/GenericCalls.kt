package cases

import kotlin.reflect.KParameter
import kotlin.reflect.KTypeParameter

private val callReads = mutableListOf<String>()

enum class CallTargetFlag { YES; init { callReads += "target" } }
annotation class ReadCallTarget(val signal: CallTargetFlag = CallTargetFlag.YES)
@ReadCallTarget interface CallTargetBound

enum class CallMethodFlag { YES; init { callReads += "method" } }
annotation class ReadCallMethod(val signal: CallMethodFlag = CallMethodFlag.YES)
@ReadCallMethod interface CallMethodBound

enum class CallAbsentOwnerFlag { YES; init { callReads += "owner" } }
annotation class ReadCallAbsentOwner(val signal: CallAbsentOwnerFlag = CallAbsentOwnerFlag.YES)
@ReadCallAbsentOwner interface CallAbsentOwnerBound

enum class CallAbsentMethodFlag { YES; init { callReads += "missing" } }
annotation class ReadCallAbsentMethod(val signal: CallAbsentMethodFlag = CallAbsentMethodFlag.YES)
@ReadCallAbsentMethod interface CallAbsentMethodBound

enum class CallPropertyFlag { YES; init { callReads += "property" } }
annotation class ReadCallProperty(val signal: CallPropertyFlag = CallPropertyFlag.YES)
@ReadCallProperty interface CallPropertyBound

enum class CallSetterFlag { YES; init { callReads += "setter" } }
annotation class ReadCallSetter(val signal: CallSetterFlag = CallSetterFlag.YES)
@ReadCallSetter interface CallSetterBound

private class CallValue : CallTargetBound, CallAbsentOwnerBound, CallPropertyBound, CallSetterBound

class CalledOwner<T : CallTargetBound> {
    fun <R : CallMethodBound> take(value: T): R? = null
}

class MissingOwner<T : CallAbsentOwnerBound> {
    fun <R : CallAbsentMethodBound> take(value: T): R? = null
}

class CapturedOwner<T : CallPropertyBound, U : CallSetterBound> {
    var item: T? = null
    var next: U? = null
}

fun compareGenericCalls() {
    val called = CalledOwner::class.members.single { it.name == "take" }
    val complete = mapOf(called.parameters.first() to CalledOwner<CallValue>(), called.parameters.last() to CallValue())
    val tracked = object : Map<KParameter, Any?> by complete {
        override fun containsKey(key: KParameter): Boolean {
            callReads += "key${key.index}"
            return complete.containsKey(key)
        }
    }
    check(called.callBy(tracked) == null)
    println("case generic-caller named $callReads")
    callReads.clear()
    val missing = MissingOwner::class.members.single { it.name == "take" }
    check(runCatching { missing.callBy(emptyMap()) }.exceptionOrNull() is IllegalArgumentException)
    println("case generic-caller missing $callReads")
    callReads.clear()
    val owner = CapturedOwner<CallValue, CallValue>()
    val item = owner::item
    check(item.get() == null && item.returnType == item.returnType)
    println("case generic-caller token $callReads")
    check(item.getter.returnType.classifier is KTypeParameter)
    println("case generic-caller classifier $callReads")
    val setter = owner::next.setter
    setter.callBy(mapOf(setter.parameters.single() to null))
    println("case generic-caller setter $callReads")
}
