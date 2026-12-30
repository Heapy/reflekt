package cases

import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.KProperty1
import kotlin.reflect.full.companionObject
import kotlin.reflect.full.createInstance
import kotlin.reflect.full.declaredMembers
import kotlin.reflect.full.isSubclassOf
import kotlin.reflect.full.memberProperties
import kotlin.reflect.typeOf

private val classReads = mutableListOf<String>()

enum class ClassFlag { YES; init { classReads += "owner" } }
enum class ParentFlag { YES; init { classReads += "parent" } }
enum class InterfaceFlag { YES; init { classReads += "interface" } }
enum class CreationFlag { YES; init { classReads += "creation" } }
enum class ConstructorFlag { YES; init { classReads += "constructor" } }
enum class RelationFlag { YES; init { classReads += "relation" } }

annotation class ReadClass(val value: ClassFlag = ClassFlag.YES)
annotation class ReadParent(val value: ParentFlag = ParentFlag.YES)
annotation class ReadInterface(val value: InterfaceFlag = InterfaceFlag.YES)
annotation class ReadCreation(val value: CreationFlag = CreationFlag.YES)
annotation class ReadConstructors(val value: ConstructorFlag = ConstructorFlag.YES)
annotation class ReadRelation(val value: RelationFlag = RelationFlag.YES)

@ReadParent open class HeaderParent
@ReadInterface interface HeaderContract
@ReadClass class HeaderChild : HeaderParent(), HeaderContract {
    fun ping() = "ok"
}

@ReadCreation class HeaderCreation
@ReadConstructors class HeaderConstructor
@ReadRelation class HeaderRelation

enum class BeforeCompanion { YES; init { classReads += "before" } }
enum class AtCompanion { YES; init { classReads += "companion" } }
enum class AfterCompanion { YES; init { classReads += "after" } }
annotation class ReadBefore(val value: BeforeCompanion = BeforeCompanion.YES)
annotation class ReadCompanion(val value: AtCompanion = AtCompanion.YES)
annotation class ReadAfter(val value: AfterCompanion = AfterCompanion.YES)
@ReadBefore open class NestedBase
class HeaderOrder {
    private class Zebra : NestedBase()
    @ReadCompanion companion object
    @ReadAfter class Apple
    fun ping() = "ok"
}

enum class GetterOwner { YES; init { classReads += "getter" } }
enum class SetterOwner { YES; init { classReads += "setter" } }
enum class SetterContract { YES; init { classReads += "contract" } }
annotation class ReadGetterOwner(val value: GetterOwner = GetterOwner.YES)
annotation class ReadSetterOwner(val value: SetterOwner = SetterOwner.YES)
annotation class ReadSetterContract(val value: SetterContract = SetterContract.YES)
@ReadGetterOwner class HeaderReader(val value: String)
@ReadSetterContract interface HeaderWritable
@ReadSetterOwner class HeaderWriter : HeaderWritable {
    var status = "open"
}

private fun compareAccessorHeaders() {
    classReads.clear()
    val getter = HeaderReader::value.getter
    check(getter.name == "<get-value>" && getter.property.name == "value")
    println("case class-annotations getter $classReads")
    check(getter.callBy(mapOf(getter.parameters.single() to HeaderReader("read"))) == "read")
    check(classReads == listOf("getter"))
    classReads.clear()
    val writer = HeaderWriter()
    val setter = writer::status.setter
    check(setter.name == "<set-status>" && setter.property.name == "status")
    println("case class-annotations setter $classReads")
    setter.invoke("closed")
    check(writer.status == "closed")
    println("case class-annotations write $classReads")
}

private fun declared(type: KClass<*>) = type.declaredMembers.single().name
private fun constructors(type: KClass<*>) = type.constructors.size
private fun companion(type: KClass<*>) = type.companionObject

enum class TypeInput { YES; init { classReads += "input" } }
enum class TypeOutput { YES; init { classReads += "output" } }
enum class TypeOther { YES; init { classReads += "other" } }
enum class TypeTag { YES; init { classReads += "tag" } }
annotation class ReadSignatureInput(val value: TypeInput = TypeInput.YES)
annotation class ReadSignatureOutput(val value: TypeOutput = TypeOutput.YES)
annotation class ReadSignatureOther(val value: TypeOther = TypeOther.YES)
annotation class ReadSignatureTag(val value: TypeTag = TypeTag.YES)
@ReadSignatureInput class HeaderInput
@ReadSignatureOutput class HeaderOutput
@ReadSignatureOther class HeaderOther
@ReadSignatureTag class HeaderTag

class HeaderSignatures {
    fun route(value: HeaderInput?): HeaderOutput? = null
    fun accept(value: HeaderOther?) = value
    val tags: List<HeaderTag> = emptyList()
}

private fun signatureNames(type: KClass<*>) = type.declaredMembers.map { it.name }

private fun compareSignatureHeaders() {
    classReads.clear()
    val target = HeaderSignatures()
    check(target::route.invoke(null) == null && target.tags.isEmpty() && classReads.isEmpty())
    val names = signatureNames(HeaderSignatures::class)
    check(names.size == 3 && names.toSet() == setOf("tags", "accept", "route"))
    println("case signature-annotations members $names $classReads")
    val getter = target::tags.getter
    check(getter.name == "<get-tags>")
    println("case signature-annotations getter $classReads")
    check(getter.parameters.isEmpty())
    println("case signature-annotations bound $classReads")

    val route = HeaderSignatures::route
    check(route.annotations.isEmpty() && route.parameters.first().annotations.isEmpty())
    println("case caller-annotations receiver $classReads")
    check(route.parameters.last().annotations.isEmpty())
    println("case caller-annotations value $classReads")
    check(runCatching { target::accept.callBy(emptyMap()) }.exceptionOrNull() is IllegalArgumentException)
    println("case caller-annotations missing $classReads")
}

enum class FinalFlag { YES; init { classReads += "final" } }
enum class OpenFlag { YES; init { classReads += "open" } }
enum class BaseFlag { YES; init { classReads += "base" } }
enum class ChildFlag { YES; init { classReads += "child" } }
annotation class ReadFinal(val value: FinalFlag = FinalFlag.YES)
annotation class ReadOpen(val value: OpenFlag = OpenFlag.YES)
annotation class ReadBase(val value: BaseFlag = BaseFlag.YES)
annotation class ReadChild(val value: ChildFlag = ChildFlag.YES)
@ReadFinal class HeaderFinal
@ReadOpen open class HeaderOpen
@ReadBase open class HeaderBase
@ReadChild class HeaderArgument

open class OverloadParent {
    fun handle(arg: HeaderArgument) = arg
}

class HeaderOverloads : OverloadParent() {
    fun choose(arg: HeaderFinal?) = arg
    fun choose(arg: HeaderOpen?) = arg
    fun handle(arg: HeaderBase) = arg
    val choose = 1
}

private fun compareOverloadHeaders() {
    classReads.clear()
    check(HeaderOverloads::class.declaredMembers.count { it.name == "choose" } == 3)
    println("case overload-annotations declared $classReads")
    val reference: KProperty1<HeaderOverloads, Int> = HeaderOverloads::choose
    check(reference.parameters.size == 1)
    println("case overload-annotations property $classReads")
    check(HeaderOverloads::class.memberProperties.single().name == "choose")
    println("case overload-annotations inherited $classReads")
}

enum class TypePayload { YES; init { classReads += "payload" } }
enum class TypeKey { YES; init { classReads += "key" } }
enum class TypeSlot { YES; init { classReads += "slot" } }
annotation class ReadPayload(val value: TypePayload = TypePayload.YES)
annotation class ReadKey(val value: TypeKey = TypeKey.YES)
annotation class ReadSlot(val value: TypeSlot = TypeSlot.YES)
@ReadPayload class HeaderPayload
@ReadKey interface HeaderKey
@ReadSlot class HeaderSlot

class HeaderRequest(payload: HeaderPayload?, key: HeaderKey?) {
    var slot: HeaderSlot? = null
}

enum class TypeFirst { YES; init { classReads += "first" } }
enum class TypeCode { YES; init { classReads += "code" } }
enum class TypeLast { YES; init { classReads += "last" } }
enum class TypeResult { YES; init { classReads += "result" } }
enum class TypeMethod { YES; init { classReads += "method" } }
annotation class ReadFirst(val value: TypeFirst = TypeFirst.YES)
annotation class ReadCode(val value: TypeCode = TypeCode.YES)
annotation class ReadLast(val value: TypeLast = TypeLast.YES)
annotation class ReadResult(val value: TypeResult = TypeResult.YES)
annotation class ReadHeaderMethod(val value: TypeMethod = TypeMethod.YES)
@ReadFirst class HeaderFirst
@ReadCode @JvmInline value class HeaderCode(val id: Int)
@ReadLast class HeaderLast
@ReadResult class HeaderResult

class HeaderDefaults {
    @ReadHeaderMethod fun convert(first: HeaderFirst?, code: HeaderCode = HeaderCode(1), last: HeaderLast?): HeaderResult? {
        check(code.id == 1)
        return null
    }
}

private fun compareCallerHeaders() {
    classReads.clear()
    val ctor = ::HeaderRequest
    val request = ctor.invoke(null, null)
    check(ctor.parameters.size == 2 && classReads.isEmpty())
    check(ctor.annotations.isEmpty())
    println("case caller-annotations constructor $classReads")
    val rejected = object : Map<KParameter, Any?> by emptyMap() {
        override fun containsKey(key: KParameter): Boolean {
            classReads += "contains"
            error("rejected")
        }
    }
    check(runCatching { ctor.callBy(rejected) }.exceptionOrNull()?.message == "rejected")
    check(ctor.parameters.first().annotations.isEmpty())
    println("case caller-annotations parameter $classReads")
    classReads.clear()
    val slot = HeaderRequest::slot
    slot.set(request, null)
    check(slot.get(request) == null && classReads.isEmpty())
    check(slot.setter.parameters.last().annotations.isEmpty())
    println("case caller-annotations implicit $classReads")
    slot.setter.call(request, null)
    println("case caller-annotations setter $classReads")

    classReads.clear()
    val convert = HeaderDefaults::convert
    val keys = convert.parameters
    check(runCatching { convert.callBy(rejected) }.exceptionOrNull()?.message == "rejected")
    println("case caller-annotations rejected $classReads")
    check(convert.callBy(mapOf(keys[0] to HeaderDefaults(), keys[1] to null, keys[3] to null)) == null)
    println("case caller-annotations omitted $classReads")
}

enum class BoundClassFlag { YES; init { classReads += "class" } }
enum class BoundInterfaceFlag { YES; init { classReads += "interface" } }
enum class BoundArgumentFlag { YES; init { classReads += "argument" } }
enum class BoundVariableFlag { YES; init { classReads += "variable" } }

annotation class ReadBoundClass(val value: BoundClassFlag = BoundClassFlag.YES)
annotation class ReadBoundInterface(val value: BoundInterfaceFlag = BoundInterfaceFlag.YES)
annotation class ReadBoundArgument(val value: BoundArgumentFlag = BoundArgumentFlag.YES)
annotation class ReadBoundVariable(val value: BoundVariableFlag = BoundVariableFlag.YES)

@ReadBoundClass open class ResultBound
@ReadBoundInterface interface OtherBound
@ReadBoundArgument interface ArgumentBound
@ReadBoundVariable interface VariableBound

class HeaderBounds {
    fun <T> result(value: T): T where T : ResultBound, T : OtherBound = value
    fun <T : List<ArgumentBound>> input(value: T) = value
    fun <T : VariableBound> unused(value: Int) = value
}

enum class ReceiverBoundFlag { YES; init { classReads += "receiver" } }
enum class TokenBoundFlag { YES; init { classReads += "token" } }
enum class RepeatedBoundFlag { YES; init { classReads += "repeated" } }
annotation class ReadReceiverBound(val value: ReceiverBoundFlag = ReceiverBoundFlag.YES)
annotation class ReadTokenBound(val value: TokenBoundFlag = TokenBoundFlag.YES)
annotation class ReadRepeatedBound(val value: RepeatedBoundFlag = RepeatedBoundFlag.YES)

@ReadReceiverBound interface ReceiverBound
@ReadTokenBound interface TokenBound
@ReadRepeatedBound interface RepeatedBound
class BoundValue : ReceiverBound, TokenBound, RepeatedBound

class HeaderVariables<R : ReceiverBound, T : TokenBound, V : RepeatedBound> {
    fun identity(value: V): T? = null
    fun native() = typeOf<List<T?>>().arguments.single().type!!
}

private fun compareVariableHeaders() {
    classReads.clear()
    val method = HeaderVariables::class.declaredMembers.single { it.name == "identity" }
    val receiver = method.parameters.first().type
    val input = method.parameters.last()
    val result = method.returnType
    val native = HeaderVariables<BoundValue, BoundValue, BoundValue>().native()
    check(receiver.arguments.size == 3 && result.isMarkedNullable && !input.type.isMarkedNullable)
    check(result == method.returnType)
    println("case variable-annotations cold $classReads")
    check(receiver.arguments.first().type!!.classifier != null)
    println("case variable-annotations receiver $classReads")
    check(native == result && result == native && result.hashCode() == native.hashCode())
    println("case variable-annotations token $classReads")
    check(input.type == input.type)
    println("case variable-annotations repeated $classReads")
}

private fun compareBoundHeaders() {
    classReads.clear()
    val methods = HeaderBounds::class.declaredMembers
    val result = methods.single { it.name == "result" }
    val input = methods.single { it.name == "input" }
    val unused = methods.single { it.name == "unused" }
    check(result.parameters.size == 2 && !result.parameters.first().type.isMarkedNullable)
    check(input.parameters.last().annotations.isEmpty())
    println("case bound-annotations keys $classReads")
    check(!result.returnType.isMarkedNullable)
    println("case bound-annotations result $classReads")
    classReads.clear()
    check(!input.parameters.last().type.isMarkedNullable)
    println("case bound-annotations input $classReads")
    classReads.clear()
    check(unused.typeParameters.size == 1)
    println("case bound-annotations variables $classReads")
}

fun compareClassAnnotations() {
    val instance = HeaderChild()
    check(HeaderChild::class.simpleName == "HeaderChild" && HeaderChild::class.isInstance(instance))
    check(instance::ping.invoke() == "ok" && classReads.isEmpty())
    check(HeaderChild::class.isFinal)
    println("case class-annotations modifiers $classReads")
    check(declared(HeaderChild::class) == "ping")
    println("case class-annotations declared $classReads")
    check(HeaderChild::class.members.single { it.name == "ping" }.call(instance) == "ok")
    println("case class-annotations inherited $classReads")

    classReads.clear()
    check(HeaderCreation::class.createInstance()::class == HeaderCreation::class)
    check(constructors(HeaderConstructor::class) == 1)
    println("case class-annotations construction $classReads")
    classReads.clear()
    check(HeaderRelation::class.isSubclassOf(HeaderRelation::class) && classReads.isEmpty())
    check(HeaderRelation::class.isSubclassOf(Any::class))
    println("case class-annotations subclass $classReads")
    compareAccessorHeaders()
    classReads.clear()
    check(companion(HeaderOrder::class) == HeaderOrder.Companion::class)
    println("case class-annotations companion $classReads")
    check(declared(HeaderOrder::class) == "ping")
    println("case class-annotations nested $classReads")
    compareSignatureHeaders()
    compareCallerHeaders()
    compareOverloadHeaders()
    compareInheritedOverloads()
    compareBoundHeaders()
    compareVariableHeaders()
    compareGenericCalls()
}
