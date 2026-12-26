package cases

import kotlin.reflect.*
import kotlin.reflect.full.*

open class Root
annotation class Label(val number: Int)

fun exercise(type: KClass<*>, value: Any?) {
    val ctor = type.primaryConstructor!!
    val arg = ctor.parameters.single()
    val instance = ctor.callBy(if (arg.isOptional) emptyMap() else mapOf(arg to value))
    val render = type.memberFunctions.single { it.name == "render" }
    val result = render.callBy(mapOf(render.instanceParameter!! to instance))
    val field = type.declaredMemberProperties.single().call(instance)
    val annotation = type.findAnnotation<Label>()?.number
    println("case ${type.simpleName} ${type.isSubclassOf(Root::class)} $annotation ${arg.isOptional} " +
        "${arg.type.classifier == String::class} ${arg.type.isMarkedNullable} $field $result")
}

@Repeatable annotation class Tag(val id: String)
@Tag("first") @Tag("second") class Tagged
interface Source<out T>
class TextSource : Source<String>

fun main() {
    matrix()
    println("case repeat " + Tagged::class.findAnnotations<Tag>().map { it.id })
    println("case types " + listOf(
        typeOf<TextSource>().isSubtypeOf(typeOf<Source<CharSequence>>()),
        typeOf<Source<Int>>().isSupertypeOf(typeOf<TextSource>()),
        typeOf<Source<*>>().isSupertypeOf(typeOf<Source<String>>()),
        typeOf<List<String>>().isSubtypeOf(typeOf<List<Any?>>()),
        typeOf<String?>().isSubtypeOf(typeOf<String>()),
    ))
}
