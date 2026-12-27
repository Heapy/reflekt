package io.heapy.reflekt.plugin.recognition

import io.heapy.reflekt.plugin.recognition.Form.*
import io.heapy.reflekt.plugin.recognition.Rule.Helper

private fun Registration.access(pkg: String, get: String, set: String) {
    extension("KCallable", "isAccessible", BOOLEAN, Helper(get), pkg = pkg)
    extension("KCallable", "isAccessible", UNIT, Helper(set), SET, parameters = listOf(BOOLEAN), pkg = pkg)
}

internal fun Registration.kotlinExtensions() {
    access("jvm", "indexedAccessible", "setIndexedAccessible")
    extension("KClass", "cast", "*", Helper("checkedCast", TypeArguments.ERASED_CAST, LiteralOperation.CAST, mayFallback = false), FUNCTION, 1, listOf(ANY))
    extension("KClass", "safeCast", "*", Helper("indexedSafeCast", TypeArguments.NARROW_RESULT, LiteralOperation.SAFE_CAST, mayFallback = false), FUNCTION, 1, listOf(ANY))
    extension("KClass", "isSubclassOf", BOOLEAN, Helper("indexedIsSubclassOf", mayFallback = false), FUNCTION, parameters = listOf(CLASS))
    extension("KClass", "isSuperclassOf", BOOLEAN, Helper("indexedIsSuperclassOf", mayFallback = false), FUNCTION, parameters = listOf(CLASS))
    extension("KType", "isSubtypeOf", BOOLEAN, Helper("indexedIsSubtypeOf"), FUNCTION, parameters = listOf("$api.KType"))
    extension("KType", "isSupertypeOf", BOOLEAN, Helper("indexedIsSupertypeOf"), FUNCTION, parameters = listOf("$api.KType"))
    extension("KClassifier", "createType", "$api.KType", Helper("indexedCreateType"), FUNCTION,
        parameters = listOf(LIST, BOOLEAN, LIST))
    extension("KCallable", "instanceParameter", "$api.KParameter", Helper("indexedInstanceParameter"))
    extension("KCallable", "extensionReceiverParameter", "$api.KParameter", Helper("indexedExtensionReceiverParameter"))
    extension("KCallable", "valueParameters", LIST, Helper("indexedValueParameters"))
    extension("KCallable", "contextParameters", LIST, Helper("indexedContextParameters"))
    extension("KCallable", "findParameterByName", "$api.KParameter", Helper("indexedFindParameterByName"), FUNCTION,
        parameters = listOf(STRING))
    extension("KCallable", "callSuspend", "*", Helper("indexedCallSuspend"), FUNCTION, 1, listOf(VARARGS), suspending = true)
    extension("KCallable", "callSuspendBy", "*", Helper("indexedCallSuspendBy"), FUNCTION, 1, listOf(MAP), suspending = true)
    extension("KAnnotatedElement", "findAnnotation", "*", Helper("indexedFindAnnotation"), FUNCTION, 1)
    extension("KAnnotatedElement", "hasAnnotation", BOOLEAN, Helper("indexedHasAnnotation"), FUNCTION, 1)
    extension("KAnnotatedElement", "findAnnotations", LIST, Helper("indexedFindAnnotations"), FUNCTION, 1)
    extension("KAnnotatedElement", "findAnnotations", LIST, Helper("indexedAnnotationsOf"), FUNCTION, 1, listOf(CLASS))
}

internal fun Registration.liteExtensions() {
    access("full", "liteAccessible", "setLiteAccessible")
    extension("KCallable", "callSuspend", "*", Helper("liteCallSuspend"), FUNCTION, 1, listOf(VARARGS), suspending = true)
    fun mapping(owner: String, name: String, result: String, helper: String, generics: Int = 0) =
        extension(owner, name, result, Helper(helper), generics = generics, pkg = "jvm")

    extension(JAVA_CLASS, "kotlin", "$api.KClass", Helper("liteClass", literal = LiteralOperation.LITE_CLASS),
        generics = 1, pkg = "jvm")
    mapping(JAVA_CLASS, "kotlinPackage", "$api.KPackage", "litePackage", 1)
    mapping("$JVM.Method", "kotlinFunction", "$api.KFunction", "liteFunctionFromMethod")
    mapping("$JVM.Constructor", "kotlinFunction", "$api.KFunction", "liteFunctionFromConstructor", 1)
    mapping("$JVM.Field", "kotlinProperty", "$api.KProperty", "litePropertyFromField")
    mapping("KClass", "java", JAVA_CLASS, "liteJava", 1)
    mapping("KDeclarationContainer", "companionObject", "$api.KClass", "liteCompanion")
    mapping("KFunction", "javaConstructor", "$JVM.Constructor", "liteJavaConstructor", 1)
    mapping("KFunction", "javaMethod", "$JVM.Method", "liteJavaMethod")
    mapping("KProperty", "javaGetter", "$JVM.Method", "liteJavaGetter")
    mapping("KMutableProperty", "javaSetter", "$JVM.Method", "liteJavaSetter")
    mapping("KProperty", "javaField", "$JVM.Field", "liteJavaField")
    mapping("KType", "javaType", "$JVM.Type", "liteJavaType")
}
