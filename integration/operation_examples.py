"""Independent, executable API examples. REPORT binds each example to the visited symbol."""
from pathlib import Path
import csv
import hashlib

BASE = Path(__file__).with_name("operations")
VERSIONS = ("2.4.21", "2.5.0")


def inventory(path, kotlin):
    with path.open(encoding="utf-8") as source:
        rows = list(csv.DictReader(source, delimiter="\t"))
    fields = {"kotlin", "operation", "types", "path", "target", "modifier"}
    if any(row.keys() != fields or not all(row.values()) or not row["modifier"].isdecimal() for row in rows):
        raise ValueError(f"Incomplete registry in {path}")
    by_key = {row["operation"]: row for row in rows}
    if not rows or len(rows) != len(by_key) or any(row["kotlin"] != kotlin for row in rows):
        raise ValueError(f"Empty, duplicate or wrong-version registry in {path}")
    return by_key


def test_id(key):
    api, _, owner, form, name, *_ = key.split("|")
    receiver = owner.rsplit(".", 1)[-1]
    suffix = hashlib.sha256(key.encode()).hexdigest()[:10]
    return f"{api.lower()}_{receiver}_{form.lower()}_{name}_{suffix}"


def binding(key, platform):
    api, _, receiver, form, name, generic, args, result, _ = key.split("|")
    host = receiver.split(".")[-1]
    if api == "DSL":
        return dsl(name, generic, args)
    if name == "typeOf":
        return "Unit", "Unit", "kotlin.reflect.typeOf<Sample>().classifier == type", None
    if host.startswith("KProperty") or host.startswith("KMutableProperty"):
        return property_binding(host, name)
    mapping = {
        "KClass": ("KClass<Sample>", "type"),
        "KDeclarationContainer": ("KDeclarationContainer", "type"),
        "KAnnotatedElement": ("KAnnotatedElement", "type"),
        "KPackage": ("KPackage<*>", "file.kotlinPackage"),
        "KClassifier": ("KClass<Sample>" if name == "starProjectedType" else "KClassifier", "type"),
        "KCallable": ("KCallable<*>", "plus"),
        "KFunction": ("KFunction<*>", "plus"),
        "KParameter": ("KParameter", "plus.parameters.last()"),
        "Accessor": ("KProperty.Accessor<*>", "prop.getter"),
        "KType": ("KType", "prop.returnType"),
        "KTypeParameter": ("KTypeParameter", "box.typeParameters.single()"),
        "KTypeProjection": ("KTypeProjection", "KTypeProjection.covariant(prop.returnType)"),
        "Companion": ("KTypeProjection.Companion", "KTypeProjection"),
        "Class": ("Class<*>", "file" if name == "kotlinPackage" else "Sample::class.java"),
        "Constructor": ("java.lang.reflect.Constructor<*>", "Sample::class.java.getConstructor(Int::class.java)"),
        "Field": ("java.lang.reflect.Field", 'Sample::class.java.getDeclaredField("value")'),
        "Method": ("java.lang.reflect.Method", 'Sample::class.java.getDeclaredMethod("plus", Int::class.java)'),
        "Function": ("Function<Int>", "::source"),
    }
    typ, value = mapping[host]
    if name == "javaConstructor":
        typ, value = "KFunction<Sample>", "type.constructors.single()"
    if name == "contextParameters":
        value = 'type.members.single { it.name == "labelled" }'
    if name == "extensionReceiverParameter":
        value = 'type.members.single { it.name == "append" }'
    if name in ("callSuspend", "callSuspendBy"):
        value = 'type.members.single { it.name == "delay" }'
    if form == "SET":
        return typ, value, "isAccessible = true", "input.isAccessible"
    if form == "FUNCTION":
        expression = {
            "call": "call(item, 5)",
            "callBy": "callBy(mapOf(input.parameters.first() to item))",
            "callSuspend": "callSuspend(item, 11)",
            "callSuspendBy": "callSuspendBy(mapOf(input.parameters.first() to item, input.parameters.last() to 8))",
            "findParameterByName": 'findParameterByName("delta")?.name',
            "isInstance": "isInstance(item)",
            "createInstance": "createInstance().value",
            "createType": "createType(nullable = true).isMarkedNullable",
            "cast": "cast(item) === item",
            "safeCast": "safeCast(1) == null",
            "findAnnotation": "findAnnotation<Mark>()?.id",
            "hasAnnotation": "hasAnnotation<Mark>()",
            "findAnnotations": "findAnnotations(Mark::class).map { it.id }"
                               if args else "findAnnotations<Mark>().map { it.id }",
            "isSubclassOf": "isSubclassOf(Base::class)",
            "isSuperclassOf": "isSuperclassOf(type)",
            "isSubtypeOf": "isSubtypeOf(input)",
            "isSupertypeOf": "isSupertypeOf(input)",
            "withNullability": "withNullability(true)",
            "invariant": "invariant(prop.returnType).variance",
            "contravariant": "contravariant(prop.returnType).variance",
            "covariant": "covariant(prop.returnType).variance",
            "reflect": "reflect()",
        }[name]
        return typ, value, expression, None
    if name == "java":
        name = "toJava"
    if name == "kotlin":
        name = "toLite"
    suffix = {
        "name": "", "annotations": ".filterIsInstance<Mark>().map { it.id }",
        "container": " == type", "property": ".name", "isAccessible": "", "STAR": ".variance",
        "objectInstance": " == null", "companionObjectInstance": " === Sample.Companion",
        "companionObject": "?.simpleName", "primaryConstructor": "?.parameters?.size",
        "sealedSubclasses": ".size", "nestedClasses": ".map { it.simpleName }.sortedBy { it }",
        "constructors": ".map { it.parameters.size }.sorted()", "arguments": ".size",
        "superclasses": ".map { it.simpleName }", "allSuperclasses": ".map { it.simpleName }.sortedBy { it }",
        "supertypes": ".size", "allSupertypes": ".size", "typeParameters": ".map { it.name }",
        "upperBounds": ".size", "starProjectedType": ".isMarkedNullable", "classifier": ".let { (it as KClass<*>).simpleName }",
        "parameters": ".map { it.name }", "contextParameters": ".map { it.name }", "valueParameters": ".map { it.name }",
        "extensionReceiverParameter": "?.kind", "instanceParameter": "?.kind", "returnType": ".isMarkedNullable",
        "type": "?.isMarkedNullable", "javaType": ".typeName", "javaMethod": "?.name",
        "javaConstructor": "?.parameterCount", "kotlinProperty": "?.name", "kotlinFunction": "?.name",
        "toJava": ".name", "toLite": ".simpleName", "kotlinPackage": ".members.any { it.name == \"source\" }",
    }.get(name)
    if suffix is None:
        if result == "kotlin.collections.Collection":
            suffix = ".map { it.name }.sorted()"
        elif platform or result.endswith((".String", ".Int", ".Boolean", ".KVisibility", ".KVariance", ".Kind")):
            suffix = ""
        else:
            raise ValueError(f"Missing observation for {key}")
    return typ, value, name + suffix, None


def property_binding(host, name):
    arity = int(host[-1]) if host[-1].isdigit() else 1
    args = ("Int", "Sample, Int", "Sample, String, Int")[arity]
    expr = ("top", "prop", "extension")[arity]
    typ = f"{host}<{args}>" if host[-1].isdigit() else f"{host}<Int>"
    getters = ("get()", "get(item)", 'get(item, "ab")')
    setters = ("set(31)", "set(item, 31)", 'set(item, "ab", 31)')
    if name == "set":
        return typ, expr, setters[arity], ("counter" if arity == 0 else "item.value")
    operations = {
        "isLateinit": name, "isLateInit": name, "isConst": name, "get": getters[arity],
        "getDelegate": ("getDelegate()", "getDelegate(item)", 'getDelegate(item, "ab")')[arity],
        "getExtensionDelegate": "getExtensionDelegate()" if arity == 1 else "getExtensionDelegate(item)",
        "getter": "getter.name", "setter": "setter.name",
        "javaGetter": "javaGetter?.name", "javaSetter": "javaSetter?.name", "javaField": "javaField?.name",
    }
    return typ, expr, operations[name], None


def dsl(name, generic, args):
    choice = name + ("Of" if generic != "0" and name in ("methods", "properties") else "")
    if args and name == "createInstance":
        choice += "Map" if "Map" in args else "Factory"
    expression = {
        "types": "types().contains(Sample::class)",
        "findClass": 'findClass("specimen.Sample") == Sample::class',
        "annotatedWith": "annotatedWith(Mark::class).contains(Sample::class)",
        "classes": "classes().withSuperType<Base>().toList().isNotEmpty()",
        "classOf": "classOf<Sample>() == Sample::class",
        "objects": "objects().withSuperType<Base>().toList().isNotEmpty()",
        "functions": "functions().withAnnotations<(Int) -> Int>().toList().any { it(3) == 6 }",
        "topLevelFunctions": 'topLevelFunctions().any { it.name == "source" }',
        "inPackage": 'inPackage("specimen").contains(Sample::class)',
        "subtypesOf": "subtypesOf(Base::class).contains(Sample::class)",
        "methods": 'methods().declaredIn(Sample::class).named("plus").toList().size == 1',
        "properties": 'properties().declaredIn(Sample::class).named("value").toList().size == 1',
        "methodsOf": 'methods<Sample>().any { it.name == "plus" }',
        "propertiesOf": 'properties<Sample>().any { it.name == "value" }',
        "constructors": "constructors<Sample>().size == 1",
        "constructor": "constructor<Sample, (Int) -> Sample>()(42).value == 42",
        "createInstance": "createInstance<Sample>().value == 17",
        "createInstanceMap": 'createInstance<Sample>(mapOf("value" to 21)).value == 21',
        "createInstanceFactory": "createInstance<Sample> { 22 }.value == 22",
    }[choice]
    return "Reflekt", "Reflekt", expression, None


def header(api, kotlin):
    if api == "DSL":
        return "package specimen\nimport io.heapy.reflekt.*\n"
    if api == "LITE":
        imports = """package specimen
import kotlinx.reflect.lite.*
import kotlinx.reflect.lite.full.*
import kotlinx.reflect.lite.jvm.*
import kotlinx.reflect.lite.jvm.kotlin as toLite
import kotlinx.reflect.lite.jvm.java as toJava

private val file = Class.forName("specimen.ModelKt")
private val type = Sample::class.java.toLite
private val box = Box::class.java.toLite
private val top get() = file.kotlinPackage.members.single { it.name == "counter" } as KMutableProperty0<Int>
"""
    else:
        experimental = ", ExperimentalCompanionExtensions::class" if kotlin == "2.5.0" else ""
        imports = f"""@file:OptIn(ExperimentalStdlibApi::class, ExperimentalContextParameters::class, ExperimentalReflectionOnLambdas::class{experimental})

package specimen
import kotlin.reflect.*
import kotlin.reflect.full.*
import kotlin.reflect.jvm.*
import kotlin.reflect.cast as stdlibCast
import kotlin.reflect.safeCast as stdlibSafeCast
import kotlin.reflect.javaType as stdlibJavaType

private val type = Sample::class
private val box = Box::class
private val top get() = ::counter
"""
    return imports + """
private val plus get() = type.members.single { it.name == "plus" } as KFunction<*>
private val prop get() = type.members.single { it.name == "value" } as KMutableProperty1<Sample, Int>
private val extension get() = type.members.single { it.name == "lengthPlus" } as KMutableProperty2<Sample, String, Int>
"""


def generate(api, registry, kotlin):
    lines = header(api, kotlin).splitlines()
    cases, calls = {}, []
    for key, row in registry.items():
        if not key.startswith(api + "|"):
            continue
        platform = row["path"] == "Platform"
        identity = test_id(key)
        typ, value, expr, post = binding(key, platform)
        lines.extend(["", f"private suspend fun {identity}(): Any? {{", "    val item = Sample()",
                      f"    val input: {typ} = {value}"])
        cases[len(lines) + 1] = key
        _, container, _, _, name, *_ = key.split("|")
        if container == "kotlin.reflect":
            if name == "typeOf":
                # A reified intrinsic takes no receiver. Guard its call with the same throwing precondition.
                expr = "let { " + expr + " }"
            else:
                expr = "stdlib" + expr[0].upper() + expr[1:]
        access = f'observe(input, "{identity}", EPOCH).{expr}'
        if post is None:
            lines.append("    return " + access)
        else:
            lines.extend(["    " + access, "    return " + post])
        lines.append("}")
        if not platform:
            calls.append(f'    runSample("{identity}", ::{identity})')
    lines.extend(["", "suspend fun main() {", *calls, "}", ""])
    return "\n".join(lines), cases
