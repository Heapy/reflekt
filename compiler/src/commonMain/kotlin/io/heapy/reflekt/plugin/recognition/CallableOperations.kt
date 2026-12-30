package io.heapy.reflekt.plugin.recognition

import io.heapy.reflekt.plugin.recognition.Form.FUNCTION
import io.heapy.reflekt.plugin.recognition.Rule.*

internal fun Registration.callables() {
    val callable = if (lite) Adapter else Callable()
    member("KCallable", "name", STRING, standard)
    member("KCallable", "parameters", LIST, callable)
    member("KCallable", "typeParameters", LIST, callable)
    member("KCallable", "returnType", "$api.KType", callable)
    member("KCallable", "visibility", "$api.KVisibility", callable)
    member("KCallable", "call", "*", callable, FUNCTION, listOf(VARARGS))
    member("KCallable", "callBy", "*", callable, FUNCTION, listOf(MAP))
    if (!lite) {
        member("KCallable", "container", "$api.KDeclarationContainer", callable, since = KotlinVersion(2, 5))
        member("KCallable", "annotations", LIST, callable)
    }
    for (name in listOf("isFinal", "isOpen", "isAbstract", "isSuspend")) {
        member("KCallable", name, BOOLEAN, callable)
    }
    for (name in listOf("isInline", "isOperator", "isInfix", "isExternal")) {
        member("KFunction", name, BOOLEAN, if (lite) Adapter else Callable(functionOnly = true))
    }
    member("KProperty", "isConst", BOOLEAN, if (lite) Adapter else Helper("indexedIsConst"))
    if (lite) member("KProperty", "isLateInit", BOOLEAN, Adapter)
    else member("KProperty", "isLateinit", BOOLEAN, Helper("indexedIsLateinit"))
    member("KProperty.Accessor", "property", "$api.KProperty", Adapter)
    member("KProperty", "getter", "$api.KProperty.Getter", if (lite) Adapter else Helper("indexedGetter"))
    member("KMutableProperty", "setter", "$api.KMutableProperty.Setter", if (lite) Adapter else Helper("indexedSetter"))
    for (arity in 0..2) accessors(arity)
}

private fun Registration.accessors(arity: Int) {
    val property = "KProperty$arity"
    val mutable = "KMutableProperty$arity"
    member(property, "getter", "$api.$property.Getter",
        if (lite) Adapter else Helper("indexedGetter$arity", TypeArguments.RECEIVER))
    member(mutable, "setter", "$api.$mutable.Setter",
        if (lite) Adapter else Helper("indexedSetter$arity", TypeArguments.RECEIVER))
    member(property, "get", "*", standard, FUNCTION, List(arity) { "*" })
    member(mutable, "set", UNIT, standard, FUNCTION, List(arity + 1) { "*" })
    if (!lite && arity == 1) {
        member(property, "getDelegate", ANY, Helper("indexedDelegate", TypeArguments.RECEIVER), FUNCTION, listOf("*"))
    }
}

internal fun Registration.types() {
    member("KTypeParameter", "name", STRING, standard)
    member("KTypeParameter", "variance", "$api.KVariance", standard)
    member("KTypeParameter", "upperBounds", LIST, standard)
    member("KTypeParameter", "isReified", BOOLEAN, standard)
    member("KParameter", "kind", "$api.KParameter.Kind", standard)
    if (!lite) member("KParameter", "annotations", LIST, standard)
    member("KParameter", "name", STRING, standard)
    member("KParameter", "type", "$api.KType", standard)
    member("KParameter", "index", INT, standard)
    member("KParameter", "isOptional", BOOLEAN, standard)
    member("KParameter", "isVararg", BOOLEAN, standard)
    member("KTypeProjection", "variance", "$api.KVariance", standard)
    member("KTypeProjection", "type", "$api.KType", standard)
    member("KTypeProjection.Companion", "STAR", "$api.KTypeProjection", standard)
    for (name in listOf("invariant", "contravariant", "covariant")) {
        member("KTypeProjection.Companion", name, "$api.KTypeProjection", Standard, FUNCTION, listOf("$api.KType"))
    }
    member("KType", "arguments", LIST, standard)
    member("KType", "classifier", "$api.KClassifier", if (lite) Adapter else Helper("indexedClassifier", mayFallback = false))
    member("KType", "isMarkedNullable", BOOLEAN, standard)
}
