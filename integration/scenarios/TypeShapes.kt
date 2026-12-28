package cases

import java.util.ArrayList
import kotlin.reflect.*
import kotlin.reflect.full.declaredMemberFunctions

typealias MyTypeAlias<T> = List<T>

interface MyInterfaceType

class MyType

class MyInheritedType : MyInterfaceType

class MyGenericType<T : CharSequence>

object MyObject

enum class MyEnumType : MyInterfaceType { MY_ENUM }

// Legacy IR type fixtures compared structurally across both reflection implementations.
interface TypeShapes {
    fun shape00(): Int.(String, Any) -> Nothing
    fun shape01(): (MyInheritedType) -> MyGenericType<String>
    fun shape02(): (String, Any) -> Nothing
    fun shape03(): () -> Unit
    fun shape04(): (MyType) -> MyType
    fun shape05(): (MyTypeAlias<Any>) -> MyGenericType<*>
    fun shape06(): () -> MutableCollection<List<Array<Any>>>
    fun shape07(): (MyInterfaceType) -> String
    fun shape08(): (MyObject) -> Number
    fun shape09(): Any
    fun shape10(): Any?
    fun shape11(): Unit
    fun shape12(): Unit?
    fun shape13(): String
    fun shape14(): String?
    fun shape15(): ArrayList<() -> Unit>?
    fun shape16(): MyObject?
    fun shape17(): MyTypeAlias<String>
    fun shape18(): MyType
    fun shape19(): List<MyInheritedType>
    fun shape20(): Array<out MyGenericType<String>>
    fun shape21(): MyObject
    fun shape22(): MyEnumType
}

private fun KType.shape(): String = buildString {
    append((classifier as KClass<*>).qualifiedName)
    if (arguments.isNotEmpty()) append(arguments.joinToString(", ", "<", ">") { argument ->
        argument.type?.let { "${argument.variance} ${it.shape()}" } ?: "*"
    })
    if (isMarkedNullable) append('?')
}

fun compareTypeShapes(type: KClass<*>) {
    val members = type.declaredMemberFunctions.sortedBy { it.name }
    check(members.size == 23)
    checkAlias(members.single { it.name == "shape17" }.returnType, typeOf<List<String>>(), typeOf<MyTypeAlias<String>>())
    val input = members.single { it.name == "shape05" }.returnType.arguments.first().type!!
    checkAlias(input, typeOf<List<Any>>(), typeOf<MyTypeAlias<Any>>())
    for (member in members) println("case ${member.name} ${member.returnType.shape()}")
}

private fun checkAlias(actual: KType, expanded: KType, alias: KType) {
    for (expected in listOf(expanded, alias)) {
        check(actual == expected && expected == actual)
        check(actual.hashCode() == expected.hashCode())
        check(actual.classifier == expected.classifier && actual.arguments == expected.arguments)
    }
}
