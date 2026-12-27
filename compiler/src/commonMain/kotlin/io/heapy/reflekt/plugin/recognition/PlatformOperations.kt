package io.heapy.reflekt.plugin.recognition

import io.heapy.reflekt.plugin.recognition.Form.FUNCTION
import io.heapy.reflekt.plugin.recognition.Rule.Unsupported

/** Known declarations for which the plugin keeps the platform implementation. */
internal fun Registration.platformOperations() {
    // Stdlib declarations are usable without Full. Its higher-priority extensions have different owners.
    add(Signature(api, "", "typeOf", FUNCTION, "$api.KType", 1), Rule.Standard)
    for (name in listOf("cast", "safeCast")) {
        add(Signature(api, CLASS, name, FUNCTION, "*", 1, listOf(ANY)), Rule.Standard)
    }
    add(Signature(api, "$api.KType", "javaType", Form.GET, "$JVM.Type"), Rule.Standard)

    member("KAnnotatedElement", "annotations", LIST, Unsupported)
    member("KDeclarationContainer", "members", COLLECTION, Unsupported)
    member("KCallable", "companionExtensionClass", CLASS, Unsupported, since = KotlinVersion(2, 5))
    member("KProperty0", "getDelegate", ANY, Unsupported, FUNCTION)
    member("KProperty2", "getDelegate", ANY, Unsupported, FUNCTION, listOf("*", "*"))
    extension("KClass", "defaultType", "$api.KType", Unsupported)
    extension("KProperty1", "getExtensionDelegate", ANY, Unsupported, FUNCTION)
    extension("KProperty2", "getExtensionDelegate", ANY, Unsupported, FUNCTION, 1, listOf("*"))
    extension("KType", "withNullability", "$api.KType", Unsupported, FUNCTION, parameters = listOf(BOOLEAN))

    fun mapping(owner: String, name: String, result: String, generics: Int = 0) =
        extension(owner, name, result, Unsupported, generics = generics, pkg = "jvm")
    mapping("KClass", "jvmName", STRING)
    mapping("KType", "jvmErasure", CLASS)
    mapping("KProperty", "javaField", "$JVM.Field")
    mapping("KProperty", "javaGetter", "$JVM.Method")
    mapping("KMutableProperty", "javaSetter", "$JVM.Method")
    mapping("KFunction", "javaMethod", "$JVM.Method")
    mapping("KFunction", "javaConstructor", "$JVM.Constructor", 1)
    mapping("KType", "javaType", "$JVM.Type")
    mapping("$JVM.Field", "kotlinProperty", "$api.KProperty")
    mapping("$JVM.Method", "kotlinFunction", "$api.KFunction")
    mapping("$JVM.Constructor", "kotlinFunction", "$api.KFunction", 1)
    extension("kotlin.Function", "reflect", "$api.KFunction", Unsupported, FUNCTION, 1, pkg = "jvm")
}
