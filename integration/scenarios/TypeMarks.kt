package cases

import kotlin.reflect.*
import kotlin.reflect.full.*

private typealias Handler<T> = T.(Int) -> T

interface MarkedTypes {
    val handler: String.(Int) -> String
    val plain: (String, Int) -> String
    val nullable: (String.(Int) -> String)?
    val nested: List<Handler<String>>
    fun <T> accept(plain: (T, Int) -> T, handler: T.(Int) -> T): Handler<T>
}

interface MarkedGeneric<T> {
    val handler: T.(Int) -> T
    val plain: (T, Int) -> T
    fun accept(plain: (T, Int) -> T, handler: T.(Int) -> T): T.(Int) -> T
}

interface MarkedChild : MarkedGeneric<String>

class MarkedProperty<T>(var handler: Handler<T>)

@Target(AnnotationTarget.TYPE)
private annotation class ForeignMark

private class ForeignType : KType by typeOf<String>() {
    override val annotations = listOf(ForeignMark())
    override val arguments: List<KTypeProjection> get() = error("Annotation lookup inspected foreign arguments")
}

private fun KType.marked(): Boolean {
    val first = findAnnotation<ExtensionFunctionType>()
    check(hasAnnotation<ExtensionFunctionType>() == (first != null))
    check(findAnnotations<ExtensionFunctionType>() == listOfNotNull(first))
    return first != null
}

private fun equivalent(first: KType, second: KType) {
    check(first == second && second == first)
    check(first.hashCode() == second.hashCode())
}

fun compareTypeMarks() {
    val literal = typeOf<(String, Int) -> String>()
    val extension = typeOf<String.(Int) -> String>()
    val properties = MarkedTypes::class.declaredMemberProperties.associate { it.name to it.returnType }
    val raw = properties.getValue("handler")
    val nested = properties.getValue("nested").arguments.single().type!!
    equivalent(raw, literal)
    equivalent(raw, extension)
    equivalent(raw, nested)
    val recreated = requireNotNull(raw.classifier).createType(raw.arguments)
    equivalent(raw, recreated)
    println("case recreated-receiver ${listOf(raw.marked(), recreated.marked())}")
    println("case receiver-types " + listOf(raw, literal, extension, nested, properties.getValue("nullable")).map { it.marked() })
    for (owner in listOf(MarkedTypes::class, MarkedGeneric::class, MarkedChild::class)) {
        val members = owner.memberProperties.associate { it.name to it.returnType }
        val callback = members.getValue("handler")
        val plain = members.getValue("plain")
        equivalent(callback, plain)
        val fn = owner.memberFunctions.single { it.name == "accept" }
        val parameters = fn.valueParameters
        equivalent(fn.returnType, parameters[0].type)
        equivalent(fn.returnType, parameters[1].type)
        val values = listOf(callback, plain, fn.returnType, parameters[0].type, parameters[1].type)
        println("case receiver-owner ${owner.simpleName} " + values.map { it.marked() })
    }
    val variable = MarkedProperty::class.declaredMemberProperties.single() as KMutableProperty1<*, *>
    val constructor = MarkedProperty::class.constructors.single()
    val types = listOf(variable.returnType, variable.getter.returnType,
        variable.setter.parameters.last().type, constructor.parameters.single().type)
    types.forEach { equivalent(it, variable.returnType) }
    println("case receiver-property " + types.map { it.marked() })
    val foreign: KType = ForeignType()
    println("external type annotations " + listOf(raw, literal, foreign).map(TypeObserver::annotationCount))
    check(foreign.findAnnotation<ForeignMark>() != null && foreign.hasAnnotation<ForeignMark>())
    check(foreign.findAnnotations<ForeignMark>().size == 1 && !foreign.marked())
}
