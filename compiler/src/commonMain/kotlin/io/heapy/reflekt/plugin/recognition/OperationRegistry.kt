package io.heapy.reflekt.plugin.recognition

import io.heapy.reflekt.ClassOperation
import io.heapy.reflekt.plugin.recognition.Form.*
import io.heapy.reflekt.plugin.recognition.Rule.*
import io.heapy.reflekt.plugin.recognition.Surface.*

/** Both the compiler and the published capability table consume this registry. */
internal object OperationRegistry {
    val entries = buildList {
        for (api in listOf(KOTLIN, LITE)) {
            Registration(api, this).apply {
                classes()
                callables()
                types()
                if (api == KOTLIN) kotlinExtensions() else liteExtensions()
            }
        }
        Registration(DSL, this).dsl()
    }

    private val bySignature = entries.associateBy { it.signature }.also {
        check(it.size == entries.size) { "Ambiguous reflection operation" }
    }

    fun match(signature: Signature): ReflectionOperation? = bySignature[signature]
}

internal class Registration(val surface: Surface, private val output: MutableList<ReflectionOperation>) {
    val api = surface.namespace
    val lite = surface == LITE
    val standard = if (lite) Adapter else Standard

    fun member(
        owner: String, name: String, result: String, rule: Rule,
        form: Form = GET, parameters: List<String> = emptyList(),
    ) {
        val receiver = "$api.$owner"
        add(Signature(receiver, receiver, name, form, result, parameters = parameters), rule)
    }

    fun extension(
        owner: String, name: String, result: String, rule: Rule,
        form: Form = GET, generics: Int = 0, parameters: List<String> = emptyList(),
        pkg: String = "full", suspending: Boolean = false,
    ) {
        val receiver = if (owner.startsWith("K")) "$api.$owner" else owner
        add(Signature("$api.$pkg", receiver, name, form, result, generics, parameters, suspending), rule)
    }

    fun add(signature: Signature, rule: Rule) {
        output += ReflectionOperation(surface, signature, rule)
    }
}

private fun Registration.classes() {
    member("KClass", "simpleName", STRING, Intrinsic.SIMPLE_NAME)
    member("KClass", "qualifiedName", STRING, Intrinsic.QUALIFIED_NAME)
    if (!lite) member("KClass", "isInstance", BOOLEAN, Intrinsic.IS_INSTANCE, FUNCTION, listOf(ANY))
    for (operation in ClassOperation.entries) {
        val name = operation.kotlinName
        val rule = ClassQuery(operation)
        fun property(result: String) = member("KClass", name, result, rule)
        when (operation) {
            ClassOperation.IS_DATA, ClassOperation.IS_INNER, ClassOperation.IS_VALUE, ClassOperation.IS_COMPANION,
            ClassOperation.IS_OPEN, ClassOperation.IS_FINAL, ClassOperation.IS_SEALED, ClassOperation.IS_ABSTRACT,
            ClassOperation.IS_FUN -> property(BOOLEAN)
            ClassOperation.VISIBILITY -> property("$api.KVisibility")
            ClassOperation.CONSTRUCTORS, ClassOperation.MEMBERS, ClassOperation.NESTED_CLASSES -> property(COLLECTION)
            ClassOperation.TYPE_PARAMETERS, ClassOperation.SUPERTYPES, ClassOperation.SEALED_SUBCLASSES -> property(LIST)
            ClassOperation.OBJECT_INSTANCE -> if (!lite) property("*")
            ClassOperation.ANNOTATIONS -> if (!lite) property(LIST)
            ClassOperation.PRIMARY_CONSTRUCTOR -> extension("KClass", name, "$api.KFunction",
                if (lite) Helper("litePrimary") else rule, generics = 1)
            ClassOperation.CREATE_INSTANCE -> if (!lite) extension("KClass", name, "*", rule, FUNCTION, 1)
            ClassOperation.STAR_PROJECTED_TYPE -> if (!lite) extension("KClassifier", name, "$api.KType", rule)
            ClassOperation.COMPANION_OBJECT -> if (!lite) extension("KClass", name, CLASS, rule)
            ClassOperation.COMPANION_OBJECT_INSTANCE -> if (!lite) extension("KClass", name, ANY, rule)
            ClassOperation.SUPERCLASSES -> if (!lite) extension("KClass", name, LIST, rule)
            ClassOperation.MEMBER_PROPERTIES, ClassOperation.DECLARED_MEMBER_PROPERTIES,
            ClassOperation.MEMBER_EXTENSION_PROPERTIES, ClassOperation.DECLARED_MEMBER_EXTENSION_PROPERTIES ->
                if (!lite) extension("KClass", name, COLLECTION, rule, generics = 1)
            ClassOperation.STATIC_FUNCTIONS, ClassOperation.STATIC_PROPERTIES, ClassOperation.DECLARED_MEMBERS,
            ClassOperation.FUNCTIONS, ClassOperation.DECLARED_FUNCTIONS, ClassOperation.MEMBER_FUNCTIONS,
            ClassOperation.DECLARED_MEMBER_FUNCTIONS, ClassOperation.MEMBER_EXTENSION_FUNCTIONS,
            ClassOperation.DECLARED_MEMBER_EXTENSION_FUNCTIONS, ClassOperation.ALL_SUPERCLASSES, ClassOperation.ALL_SUPERTYPES ->
                if (!lite) extension("KClass", name, COLLECTION, rule)
        }
    }
    if (lite) {
        member("KDeclarationContainer", "members", COLLECTION, Adapter)
        member("KPackage", "members", COLLECTION, Adapter)
    }
}

private fun Registration.dsl() {
    fun method(name: String, generics: Int, result: String, rule: Rule, vararg args: String) =
        add(Signature(api, api, name, FUNCTION, result, generics, args.toList()), rule)

    method("classOf", 1, CLASS, Intrinsic.CLASS_OF)
    method("constructor", 2, "*", Intrinsic.CONSTRUCTOR)
    method("createInstance", 1, "*", ClassQuery(ClassOperation.CREATE_INSTANCE))
    method("createInstance", 1, "*", Adapter, MAP)
    method("createInstance", 1, "*", Adapter, FUNCTION_TYPE)
    method("constructors", 1, COLLECTION, ClassQuery(ClassOperation.CONSTRUCTORS))
    method("methods", 1, COLLECTION, ClassQuery(ClassOperation.MEMBER_FUNCTIONS))
    method("properties", 1, COLLECTION, ClassQuery(ClassOperation.MEMBER_PROPERTIES))
    method("properties", 0, "io.heapy.reflekt.CallableQuery", Catalog)
    method("methods", 0, "io.heapy.reflekt.CallableQuery", Catalog)
    method("objects", 0, "io.heapy.reflekt.Objects", Catalog)
    method("classes", 0, "io.heapy.reflekt.Classes", Catalog)
    method("functions", 0, "io.heapy.reflekt.Functions", Catalog)
    method("types", 0, LIST, Catalog)
    method("topLevelFunctions", 0, LIST, Catalog)
    method("findClass", 0, CLASS, Catalog, STRING)
    method("inPackage", 0, LIST, Catalog, STRING)
    method("annotatedWith", 0, LIST, Catalog, CLASS)
    method("subtypesOf", 1, LIST, Catalog, CLASS)
}
