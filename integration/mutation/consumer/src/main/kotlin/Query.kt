package query

import kotlin.reflect.KClass
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.memberProperties
import sample.External
import sample.IndexedLeaf
import sample.LiteralLeaf
import sample.Tuple

private var evaluations = 0
private fun receiver(): KClass<Tuple> {
    evaluations++
    return Tuple::class
}

private fun generatedConstructorPreservesSlots(): String {
    val value = receiver().constructors.single().call("left", "right")
    return value.first + "," + value.second
}

private fun dynamicFlagEvaluatesReceiverOnce(): String = receiver().isFinal.toString() + "," + evaluations

private fun incrementalQuerySeesAddedProperty(): String =
    External::class.memberProperties.map { it.name }.sorted().joinToString(",")

private fun incrementalQueryFollowsJavaParent(): String {
    val literal = LiteralLeaf::class.memberFunctions
    val indexed = IndexedLeaf::class.memberFunctions
    val result = indexed.singleOrNull { it.name == "current" }?.call(IndexedLeaf())
    return listOf(literal.map { it.name }.sorted(), indexed.map { it.name }.sorted(), result).joinToString("/")
}

private fun recognitionPreservesClassFlag(): String {
    val type = receiver()
    return listOf(type.isFinal, type.isOpen, type.isAbstract).joinToString(",")
}

private fun reportRetainsUnsupportedMethod(route: String): String {
    val method = Tuple::class.java.getDeclaredMethod("getFirst")
    return method.name + "," + route
}

private fun literalFlagsUseDeclaredModality() = "${Tuple::class.isFinal},${Tuple::class.isOpen}"

private fun memberPredicatePreservesCase() = receiver().members.single { it.name == "eTag" }.name

private fun directCheckAcceptsOnlyMatchingInstances() =
    listOf(Tuple::class.isInstance(Tuple("left")), Tuple::class.isInstance("other")).joinToString(",")

class Outer {
    class Nested
}

private fun literalQueryKeepsNestedTypes() = Outer::class.nestedClasses.size.toString()
private fun dynamicOwner(): KClass<*> = Outer::class
private fun compactFactsKeepNestedTypes() = dynamicOwner().nestedClasses.size.toString()

private fun sharedSignatureEqualsKotlinReference() =
    (receiver().members.single { it.name == "scale" } == Tuple::scale).toString()

fun main(args: Array<String>) {
    val (name, expected) = args
    val value = when (name) {
        "generatedConstructorPreservesSlots" -> generatedConstructorPreservesSlots()
        "dynamicFlagEvaluatesReceiverOnce" -> dynamicFlagEvaluatesReceiverOnce()
        "incrementalQuerySeesAddedProperty" -> incrementalQuerySeesAddedProperty()
        "incrementalQueryFollowsJavaParent" -> incrementalQueryFollowsJavaParent()
        "recognitionPreservesClassFlag" -> recognitionPreservesClassFlag()
        "reportRetainsUnsupportedMethod" -> reportRetainsUnsupportedMethod(args[2])
        "literalFlagsUseDeclaredModality" -> literalFlagsUseDeclaredModality()
        "memberPredicatePreservesCase" -> memberPredicatePreservesCase()
        "directCheckAcceptsOnlyMatchingInstances" -> directCheckAcceptsOnlyMatchingInstances()
        "literalQueryKeepsNestedTypes" -> literalQueryKeepsNestedTypes()
        "compactFactsKeepNestedTypes" -> compactFactsKeepNestedTypes()
        "sharedSignatureEqualsKotlinReference" -> sharedSignatureEqualsKotlinReference()
        else -> error("Unknown test $name")
    }
    if (value != expected) throw AssertionError("$name expected $expected got $value")
    println("PASS $name $value")
}
