"""Compare public diagnostics with the source operations and the opt-in decision trace."""
from collections import Counter
import re
from urllib.parse import unquote

from compiler_mutation.plan import ROOT, VERSIONS
from compiler_mutation.runner import MARKER, normalize
import compiler_profile_history as history
from compiler_profile_inputs import ADDITIONAL_SOURCES, FIXTURES, PORTABLE_PROFILES, REPLACEMENTS, units
from decision_trace import read_trace
from mode_diagnostics import diagnostics


WARNINGS = {
    "foreign-defaults": ["14:33 annotations", "17:30 annotations"],
    "jvm-factories": [],
    "derivations": ["18:33 memberProperties", "20:29 memberProperties", "23:32 memberProperties"],
    "compatibility": [],
    "columns": [],
    "parent-shapes": ["17:37 allSupertypes", "19:32 allSuperclasses"],
    "stored": ["13:29 members", "14:29 declaredMemberProperties", "15:29 declaredMemberExtensionProperties",
               "19:30 members", "21:30 declaredMemberFunctions", "22:30 declaredMemberExtensionFunctions"],
    "dsl-owners": ["27:47 createInstance", "28:43 createInstance", "30:42 isFinal"],
    "class-queries": ["37:26 typeParameters", "39:26 supertypes", "46:23 primaryConstructor"],
    "bindings": ["57:30 declaredMemberProperties"],
    "outer-local": ["20:25 callBy", "20:43 parameters", "22:15 constructors", "23:18 isFinal", "23:34 parameters"],
    "reified": ["23:39 declaredMemberExtensionProperties", "24:51 typeParameters", "25:36 declaredMemberFunctions",
                "26:26 typeParameters", "31:62 parameters", "31:88 call", "32:18 parameters", "32:43 call"],
    "java-owners": ["18:29 call", "19:41 call"],
    "restricted": ["40:39 declaredMemberExtensionProperties", "41:33 declaredMemberExtensionProperties",
                   "42:39 declaredMemberExtensionProperties", "44:35 primaryConstructor", "45:33 primaryConstructor",
                   "allSupertypes", "memberProperties", "visibility"],
    "local-rows": ["35:31 memberFunctions", "40:34 memberProperties", "42:46 constructors"],
    "parent-rows": ["13:24 memberFunctions", "14:27 memberProperties", "19:27 memberFunctions", "22:29 memberProperties"],
    "binary-slots": ["11:22 members"],
    "links": ["memberProperties", "members"],
    "creation-full": [], "rejections": [], "lite-shadow": [],
    "inherited": ["memberProperties"],
    "related": ["call"], "related-indexed": ["call"],
}
# Multiple identical operations can have different risk. Pin their warning-free calls too.
SAFE_SITES = {
    "foreign-defaults": ["15:36 annotations", "16:33 annotations", "18:34 annotations"],
    "jvm-factories": ["9:48 createInstance", "10:49 createInstance", "11:41 createInstance", "12:30 createInstance",
                      "13:40 createInstance", "14:39 createInstance", "16:30 createInstance"],
    "derivations": ["18:59 name", "19:27 declaredMemberProperties", "19:61 name", "20:55 name",
                    "21:31 memberProperties", "21:57 name", "22:32 memberFunctions", "22:57 name", "23:58 name"],
    "compatibility": ["21:26 objectInstance", "22:29 companionObject", "23:30 companionObjectInstance",
                      "24:33 allSuperclasses", "25:28 allSupertypes", "26:24 typeOf", "27:24 typeOf", "28:24 typeOf",
                      "38:21 visibility", "39:29 visibility", "40:26 visibility", "41:23 visibility"],
    "columns": ["13:35 annotations", "14:32 annotations", "15:32 annotations"],
    "parent-shapes": ["13:63 classifier", "13:88 simpleName", "16:37 supertypes", "18:34 allSupertypes",
                      "19:57 simpleName"],
    "stored": ["9:69 name", "16:29 declaredMemberFunctions", "20:30 declaredMemberProperties",
               "24:36 members", "25:35 typeParameters"],
    "dsl-owners": ["26:26 classOf", "26:43 createInstance", "27:30 classOf", "29:25 classOf", "29:42 constructors",
                   "31:70 createInstance"],
    "class-queries": ["27:24 isFinal", "28:24 visibility", "29:24 annotations", "30:24 companionObject",
                      "31:24 companionObjectInstance", "32:32 objectInstance", "33:24 starProjectedType",
                      "33:42 classifier", "36:24 typeParameters", "38:24 supertypes", "40:24 nestedClasses",
                      "43:24 createInstance", "44:24 constructors", "45:24 primaryConstructor"],
    "bindings": ["47:69 name", "51:31 declaredMemberProperties", "52:30 declaredMemberExtensionProperties",
                 "53:29 declaredMembers", "54:28 declaredMemberFunctions", "55:27 declaredMemberFunctions",
                 "56:39 declaredMemberFunctions"],
    "outer-local": ["19:41 members", "19:61 name", "23:54 kind"],
    "reified": ["9:61 simpleName", "24:40 name", "24:79 isReified", "26:15 name", "26:54 isReified",
                "28:45 memberProperties", "28:71 name", "29:31 declaredMemberFunctions", "30:44 declaredMemberFunctions"],
    "java-owners": ["17:33 memberFunctions", "20:33 superclasses", "21:34 allSupertypes", "23:40 createInstance"],
    "lite-shadow": ["15:37 kotlin", "15:44 isFinal"],
    "local-rows": ["33:31 declaredMemberFunctions", "34:30 memberFunctions",
                   "38:34 declaredMemberProperties", "39:33 memberProperties", "43:39 annotations"],
    "parent-rows": ["7:24 declaredMemberFunctions", "8:27 declaredMemberProperties", "11:24 memberProperties",
                    "12:27 memberFunctions", "17:25 memberFunctions", "18:25 memberProperties",
                    "20:27 memberProperties", "21:29 memberFunctions"],
    "binary-slots": ["7:29 annotations", "9:30 members"],
    "creation-full": ["16:44 createInstance", "17:46 createInstance", "18:40 createInstance", "19:43 createInstance"],
    "rejections": ["13:48 createInstance", "14:46 createInstance", "15:50 createInstance", "16:42 createInstance",
                   "18:40 createInstance"],
}
# The inner class is indexed locally. Invoking a selected KCallable remains dynamic.
INNER_SITES = {
    (19, 41): ("KClass", "GET|members|0||kotlin.collections.Collection"),
    (19, 61): ("KCallable", "GET|name|0||kotlin.String"),
    (20, 25): ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*"),
    (20, 43): ("KCallable", "GET|parameters|0||kotlin.collections.List"),
    (22, 15): ("KClass", "GET|constructors|0||kotlin.collections.Collection"),
    (23, 18): ("KCallable", "GET|isFinal|0||kotlin.Boolean"),
    (23, 34): ("KCallable", "GET|parameters|0||kotlin.collections.List"),
    (23, 54): ("KParameter", "GET|kind|0||kotlin.reflect.KParameter.Kind"),
}
# Full can execute all seven operations independently. A disappearing call is observable in
# the published totals even if the application still produces the expected metadata.
MIGRATION = {
    (10, 35): ("KClass", "GET|isFinal|0||kotlin.Boolean"),
    (11, 24): ("KClass", "GET|members|0||kotlin.collections.Collection"),
    (11, 41): ("KCallable", "GET|name|0||kotlin.String"),
    (12, 26): ("KClass", "GET|constructors|0||kotlin.collections.Collection"),
    (12, 52): ("KCallable", "GET|parameters|0||kotlin.collections.List"),
    (12, 74): ("KParameter", "GET|name|0||kotlin.String"),
    (13, 24): ("KClass", "FUNCTION|isInstance|0|kotlin.Any|kotlin.Boolean"),
}
MIGRATION_WARNINGS = [
    f"{site} (indexed operation may require JVM fallback)"
    for site in ("11:24 members", "12:26 constructors", "12:52 parameters")
]
# These application calls must stay outside the reflection report. Only a public warning
# at one of their actual sites, with the original owner and signature, proves a false positive.
OWNED = {(10, 37): ("KClass", "GET|isFinal|0||kotlin.Boolean")}
REGISTRY_CALLS = {
    (11, 26): "boundary.Registry|boundary.Registry|GET|members|0||kotlin.String|false",
    (12, 27): "boundary.Registry|boundary.Registry|FUNCTION|call|0|kotlin.String|kotlin.String|false",
    (13, 15): "kotlin.io||FUNCTION|println|0|kotlin.Any|kotlin.Unit|false",
    (18, 20): "java.lang.reflect.InvocationTargetException|java.lang.reflect.InvocationTargetException|GET|cause|0||kotlin.Throwable|false",
}
BUSINESS_CALLS = {
    "owned": REGISTRY_CALLS,
    "product": {
        (10, 25): "boundary.Product|boundary.Product|GET|annotations|0||kotlin.String|false",
        (11, 28): "boundary.Product|boundary.Product|FUNCTION|call|0|kotlin.String|kotlin.String|false",
        (14, 15): "kotlin.io||FUNCTION|println|0|kotlin.Any|kotlin.Unit|false",
    },
}
UNSUPPORTED = {
    "enums": ("REPORT.enums", []),
    "foreign": ("REPORT.enums", ["pigment"]),
    "dispatch": ("REPORT.dispatch", ["17:28 invoke"]),
}
# The two invoke calls have different dispatch rules despite identical source tokens.
LITE = "kotlinx.reflect.lite"
ACTION = LITE + ".KAction"
DISPATCH = {
    (16, 27): (ACTION, "invoke", "", "kotlin.Int"),
    (17, 28): (LITE, "invoke", "kotlin.Int", "kotlin.Int"),
    (18, 25): (LITE, "bonus", "", "kotlin.Int"),
    (19, 23): (ACTION, "equals", "kotlin.Any", "kotlin.Boolean"),
    (20, 23): (ACTION, "hashCode", "", "kotlin.Int"),
    (21, 24): (ACTION, "toString", "", "kotlin.String"),
}
COMPOUND = ["12:5 uses get", "12:5 uses set", "13:19 uses get", "13:19 uses get #2", "13:19 uses set",
            "16:29 getDeclaredMethod", "18:24 invoke", "20:16 invoke"]
WIRE = ["%7C", "%25", "%2C", "été"]


INDEXED_REASON = "indexed operation may require JVM fallback"
UNSUPPORTED_REASON = "unsupported operation requires JVM reflection"
CLASS_RECEIVER_REASON = "class index requires a KClass receiver"


def source_contract(safe, indexed, unsupported=(), *, requires_class=()):
    # A plain owner denotes a Kotlin member. Extensions, JVM and Lite specify their
    # declaring owner and receiver separately. Positions always refer to user calls.
    signatures, warnings = {}, []
    for group, reason in ((safe, None), (indexed, INDEXED_REASON), (unsupported, UNSUPPORTED_REASON),
                          (requires_class, CLASS_RECEIVER_REASON)):
        for owner, signature, *positions in group:
            name = signature.split("|")[1]
            for site in positions:
                if site in signatures:
                    raise ValueError(f"Duplicate source contract for {site}")
                signatures[site] = (owner, signature)
                if reason:
                    warnings.append(f"{site[0]}:{site[1]} {name} ({reason})")
    return signatures, sorted(warnings)


def method_contract(standard, indexed):
    def getters(entries):
        return [(owner, f"GET|{name}|0||{result}", *sites) for owner, name, result, *sites in entries]
    return source_contract(getters(standard), getters(indexed))


FULL_CLASS = ("KOTLIN", "kotlin.reflect.full", "kotlin.reflect.KClass")
FULL_ELEMENT = ("KOTLIN", "kotlin.reflect.full", "kotlin.reflect.KAnnotatedElement")
DSL = ("DSL", "io.heapy.reflekt.Reflekt", "io.heapy.reflekt.Reflekt")
FULL_CALLABLE = ("KOTLIN", "kotlin.reflect.full", "kotlin.reflect.KCallable")
JVM_CALLABLE = ("KOTLIN", "kotlin.reflect.jvm", "kotlin.reflect.KCallable")
LITE_JVM = ("LITE", LITE + ".jvm", "java.lang.Class")
TYPE_OF = (("KOTLIN", "kotlin.reflect", ""), "FUNCTION|typeOf|1||kotlin.reflect.KType")
STAR_TYPE = (("KOTLIN", "kotlin.reflect.full", "kotlin.reflect.KClassifier"),
             "GET|starProjectedType|0||kotlin.reflect.KType")
SUBTYPE = (("KOTLIN", "kotlin.reflect.full", "kotlin.reflect.KType"), "FUNCTION|isSubtypeOf|0|kotlin.reflect.KType|kotlin.Boolean")
SHEET_READER = source_contract([
    ("KClass", "GET|annotations|0||kotlin.collections.List", (19, 30), (21, 30), (22, 36)),
], [])

def callable_views(*derived):
    # K2 can name an inherited member at the static type or an intermediate owner.
    # Its actual dispatch receiver, argument types and return type must still match KCallable.call.
    return frozenset(("KOTLIN", f"kotlin.reflect.{name}", "kotlin.reflect.KCallable")
                     for name in ("KCallable", *derived))


MARKET_READER = source_contract([], [
    ("KCallable", "GET|annotations|0||kotlin.collections.List", (19, 31), (21, 32), (22, 35)),
])


# A user extension in the library's package must stay local. Validate any
# redirected call at its own source site before comparing public diagnostics.
APPLICATION_EXTENSIONS = {
    "lite-owners": source_contract([
        (("LITE", LITE + ".jvm", LITE + ".KDeclarationContainer"),
         "GET|companionObject|0||kotlinx.reflect.lite.KClass", (22, 23), (23, 24)),
    ], [])[0],
}

SOURCE_CONTRACTS = {
    "binary-arguments": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (15, 34), (16, 36), (18, 30), (31, 42), (35, 42), (41, 42),
         (68, 38), (82, 39), (92, 38), (95, 40), (96, 38), (98, 38), (99, 47), (101, 33), (103, 38), (104, 40),
         (108, 29), (118, 29), (120, 29), (121, 30), (125, 42), (127, 78), (134, 38)),
        ("KParameter", "GET|name|0||kotlin.String", (18, 94), (103, 88)),
        ("KParameter", "GET|annotations|0||kotlin.collections.List", (21, 62), (22, 64), (32, 68), (37, 88),
         (107, 78), (123, 44), (126, 63), (131, 45), (135, 59)),
        ("KProperty1", "FUNCTION|get|0|*|*", (72, 21)),
        ("KProperty2", "FUNCTION|get|0|*,*|*", (73, 21)),
        ("KMutableProperty1", "FUNCTION|set|0|*,*|kotlin.Unit", (75, 21), (86, 62)),
        ("KParameter", "GET|type|0||kotlin.reflect.KType", (97, 30), (101, 73), (105, 42), (110, 49)),
        ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (97, 35), (101, 78), (111, 28)),
        ("KType", "GET|arguments|0||kotlin.collections.List", (105, 47)),
        ("KTypeProjection", "GET|variance|0||kotlin.reflect.KVariance", (105, 66)),
        ("KType", "GET|isMarkedNullable|0||kotlin.Boolean", (112, 44)),
    ], [
        ("KMutableProperty", "GET|setter|0||kotlin.reflect.KMutableProperty.Setter", (18, 69), (22, 14), (22, 39),
         (36, 29), (130, 74), (131, 20)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (18, 76), (21, 44), (22, 46), (32, 50),
         (37, 70), (92, 61), (96, 61), (97, 12), (101, 55), (103, 70), (105, 24), (107, 50), (108, 52), (110, 31),
         (123, 16), (126, 45), (131, 27), (135, 41)),
        ("KCallable", "GET|annotations|0||kotlin.collections.List", (21, 28), (21, 80), (21, 105), (22, 21),
         (32, 16), (37, 30), (37, 50), (43, 25), (43, 61), (93, 22), (117, 23), (118, 49), (120, 51), (121, 76),
         (122, 18), (122, 54), (126, 23), (127, 93), (128, 25), (130, 23), (130, 52), (130, 81), (132, 42),
         (132, 89), (135, 19)),
        ("KProperty", "GET|getter|0||kotlin.reflect.KProperty.Getter", (21, 98), (37, 23), (43, 54), (121, 69),
         (122, 47), (130, 45), (132, 82)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (72, 43), (72, 73), (73, 50), (73, 87), (74, 26),
         (75, 54), (86, 26), (86, 104), (135, 81)),
        ("KProperty1", "GET|getter|0||kotlin.reflect.KProperty1.Getter", (72, 66)),
        ("KProperty2", "GET|getter|0||kotlin.reflect.KProperty2.Getter", (73, 80)),
        ("KMutableProperty1", "GET|setter|0||kotlin.reflect.KMutableProperty1.Setter", (75, 47), (86, 97)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (91, 32), (138, 69)),
        (FULL_ELEMENT, "FUNCTION|findAnnotations|1||kotlin.collections.List", (119, 16)),
    ]),
    "actions": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (54, 64), (55, 39), (58, 69), (60, 22)),
        ("KParameter", "GET|kind|0||kotlin.reflect.KParameter.Kind", (56, 70)),
        ("KParameter", "GET|name|0||kotlin.String", (57, 22), (61, 66)),
        ("KParameter", "GET|isOptional|0||kotlin.Boolean", (57, 33)),
        ("KParameter", "GET|isVararg|0||kotlin.Boolean", (57, 50)),
    ], [
        ("KCallable", "GET|isAbstract|0||kotlin.Boolean", (43, 18)),
        ("KCallable", "GET|isOpen|0||kotlin.Boolean", (44, 18)),
        ("KCallable", "GET|isFinal|0||kotlin.Boolean", (45, 18)),
        ("KFunction", "GET|isInline|0||kotlin.Boolean", (46, 18)),
        ("KFunction", "GET|isExternal|0||kotlin.Boolean", (47, 18)),
        ("KFunction", "GET|isInfix|0||kotlin.Boolean", (48, 18)),
        ("KFunction", "GET|isOperator|0||kotlin.Boolean", (49, 18)),
        ("KCallable", "GET|isSuspend|0||kotlin.Boolean", (50, 18)),
        (FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (54, 26)),
        ("KCallable", "GET|visibility|0||kotlin.reflect.KVisibility", (55, 50)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (56, 45), (61, 45)),
        (FULL_CLASS, "GET|declaredMemberExtensionFunctions|0||kotlin.collections.Collection", (58, 27)),
        (FULL_CLASS, "GET|declaredMemberProperties|1||kotlin.collections.Collection", (59, 24), (59, 58)),
        ("KProperty", "GET|isConst|0||kotlin.Boolean", (60, 33)),
        ("KProperty", "GET|isLateinit|0||kotlin.Boolean", (60, 47)),
        (FULL_CLASS, "GET|primaryConstructor|1||kotlin.reflect.KFunction", (61, 25)),
    ]),
    "hidden": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (7, 65), (8, 51), (10, 52), (11, 47), (11, 82)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (8, 31), (10, 32)),
        (FULL_CLASS, "FUNCTION|createInstance|1||*", (9, 30)),
    ], [
        (FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (7, 32)),
    ]),
    "private-table": source_contract([
        ("KClass", "GET|simpleName|0||kotlin.String", (8, 61), (9, 51)),
        ("KCallable", "GET|name|0||kotlin.String", (10, 69), (11, 74), (12, 74), (13, 51), (13, 73),
         (14, 52), (14, 72), (20, 80), (30, 43), (30, 61)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (14, 32)),
        (FULL_CLASS, "GET|declaredMemberProperties|1||kotlin.collections.Collection", (22, 29)),
        (FULL_CLASS, "GET|declaredMemberExtensionFunctions|0||kotlin.collections.Collection", (24, 29)),
        (FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (25, 29)),
        (FULL_CLASS, "GET|declaredMemberExtensionProperties|1||kotlin.collections.Collection", (27, 29)),
    ], [
        ("KClass", "GET|constructors|0||kotlin.collections.Collection", (6, 37)),
        ("KCallable", "GET|visibility|0||kotlin.reflect.KVisibility", (6, 59), (7, 52)),
        (FULL_CLASS, "GET|primaryConstructor|1||kotlin.reflect.KFunction", (7, 32)),
        ("KClass", "GET|nestedClasses|0||kotlin.collections.Collection", (8, 31)),
        (FULL_CLASS, "GET|companionObject|0||kotlin.reflect.KClass", (9, 34)),
        (FULL_CLASS, "GET|declaredMemberProperties|1||kotlin.collections.Collection", (10, 35)),
        (FULL_CLASS, "GET|declaredMemberExtensionProperties|1||kotlin.collections.Collection", (11, 31), (23, 29)),
        (FULL_CLASS, "GET|declaredMemberExtensionFunctions|0||kotlin.collections.Collection", (12, 32), (26, 29)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (13, 31), (30, 23)),
        (FULL_CLASS, "FUNCTION|createInstance|1||*", (16, 22)),
    ]),
    "channels": source_contract([
        ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (25, 28)),
        ("KType", "GET|arguments|0||kotlin.collections.List", (25, 56), (26, 20)),
        ("KTypeProjection", "GET|type|0||kotlin.reflect.KType", (25, 75), (27, 20)),
        ("KTypeProjection", "GET|variance|0||kotlin.reflect.KVariance", (28, 19)),
        ("KType", "GET|isMarkedNullable|0||kotlin.Boolean", (28, 36)),
        (FULL_CLASS, "GET|allSuperclasses|0||kotlin.collections.Collection", (32, 33)),
        ("KClass", "GET|simpleName|0||kotlin.String", (32, 58)),
        (FULL_CLASS, "GET|allSupertypes|0||kotlin.collections.Collection", (33, 35), (34, 32), (36, 33)),
        ("KClass", "GET|supertypes|0||kotlin.collections.List", (35, 31)),
    ], [
        (FULL_ELEMENT, "FUNCTION|hasAnnotation|1||kotlin.Boolean", (20, 10)),
    ]),
    "route-order": source_contract([], []),
    "menu-registry": source_contract([], []),
    "abstract": source_contract([], [
        (FULL_CLASS, "FUNCTION|createInstance|1||*", (20, 38)),
        *(("KClass", f"GET|{name}|0||kotlin.Boolean", (line, 14)) for line, name in enumerate((
            "isAbstract", "isSealed", "isFinal", "isOpen", "isFun", "isValue", "isInner", "isCompanion", "isData",
        ), start=33)),
    ]),
    "chart-labels": source_contract([
        ("KClass", "GET|annotations|0||kotlin.collections.List", (20, 37)),
    ], [
        ("KClass", "GET|annotations|0||kotlin.collections.List", (14, 49)),
    ]),
    "lite-parents": source_contract([
        (LITE_JVM, "GET|kotlin|1||kotlinx.reflect.lite.KClass",
         (19, 46), (20, 47), (21, 46), (22, 41), (23, 40), (24, 46)),
    ], [
        (("LITE", LITE + ".KClass", LITE + ".KClass"), "GET|supertypes|0||kotlin.collections.List", (14, 22)),
        (("LITE", LITE + ".KType", LITE + ".KType"), "GET|classifier|0||kotlinx.reflect.lite.KClassifier", (14, 43)),
        (("LITE", LITE + ".KClass", LITE + ".KClass"), "GET|simpleName|0||kotlin.String", (14, 70)),
        (("LITE", LITE + ".KClass", LITE + ".KClass"), "GET|isData|0||kotlin.Boolean", (15, 27)),
        (("LITE", LITE + ".KClass", LITE + ".KClass"), "GET|members|0||kotlin.collections.Collection", (39, 24)),
        (("LITE", LITE + ".KCallable", LITE + ".KCallable"), "GET|name|0||kotlin.String", (39, 44)),
        (("LITE", LITE + ".KCallable", LITE + ".KCallable"), "GET|parameters|0||kotlin.collections.List", (40, 34)),
        (("LITE", LITE + ".KCallable", LITE + ".KCallable"),
         "FUNCTION|callBy|0|kotlin.collections.Map|*", (41, 24), (44, 27), (48, 16)),
        (("LITE", LITE + ".KParameter", LITE + ".KParameter"), "GET|name|0||kotlin.String", (45, 27)),
        (("LITE", LITE + ".KParameter", LITE + ".KParameter"), "GET|isOptional|0||kotlin.Boolean", (42, 26)),
    ]),
    "histogram-keys": source_contract([
        ("KClass", "GET|annotations|0||kotlin.collections.List", (12, 33)),
    ], []),
    "projected-keys": source_contract(
        [(*TYPE_OF, (26, 39), (27, 45))],
        [(*STAR_TYPE, (16, 22))],
        requires_class=[(*STAR_TYPE, (17, 25))],
    ),
    "array-roles": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (27, 11), (48, 18), (49, 18)),
        ("KClass", "GET|annotations|0||kotlin.collections.List", (32, 32), (35, 34)),
    ], [
        (FULL_CLASS, "GET|declaredMembers|0||kotlin.collections.Collection", (25, 50)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (47, 54)),
        ("KCallable", "GET|visibility|0||kotlin.reflect.KVisibility", (27, 28), (49, 29)),
        ("KCallable", "GET|isFinal|0||kotlin.Boolean", (49, 46)),
    ], [
        (("JAVA", "java.lang.Class", "java.lang.Class"),
         "FUNCTION|getDeclaredMethod|0|kotlin.String,kotlin.Array...|java.lang.reflect.Method", (36, 39), (37, 35)),
        (("JAVA", "java.lang.reflect.Method", "java.lang.reflect.Method"),
         "FUNCTION|getReturnType|0||java.lang.Class", (38, 25), (39, 35)),
    ]),
    "column-labels": method_contract([
        ("KCallable", "name", "kotlin.String", (28, 37), (29, 38)),
        ("KParameter", "annotations", "kotlin.collections.List", (32, 69), (34, 34), (34, 92)),
    ], [
        ("KClass", "constructors", "kotlin.collections.Collection", (26, 22)),
        ("KClass", "members", "kotlin.collections.Collection", (27, 25)),
        ("KMutableProperty", "setter", "kotlin.reflect.KMutableProperty.Setter", (30, 24)),
        ("KClass", "annotations", "kotlin.collections.List", (32, 15)),
        ("KCallable", "annotations", "kotlin.collections.List", (32, 33), (33, 15), (33, 41), (33, 61), (34, 54)),
        ("KCallable", "parameters", "kotlin.collections.List", (32, 51), (34, 16), (34, 74)),
        ("KProperty", "getter", "kotlin.reflect.KProperty.Getter", (33, 34)),
    ]),
    "lite-owners": source_contract([
        (LITE_JVM, "GET|kotlin|1||kotlinx.reflect.lite.KClass", (20, 35), (21, 36)),
    ], []),
    "bill-totals": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (27, 43)),
        ("KParameter", "GET|name|0||kotlin.String", (28, 52)),
    ], [
        ("KClass", "GET|members|0||kotlin.collections.Collection", (27, 23)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (28, 24)),
        (FULL_CALLABLE, "FUNCTION|callSuspendBy|1|kotlin.collections.Map|*|true", (32, 23), (33, 25), (34, 25), (35, 23)),
    ]),
    "shelf-views": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (27, 69)),
        (FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (31, 55)),
        (FULL_CLASS, "GET|declaredMemberProperties|1||kotlin.collections.Collection", (32, 27), (35, 29)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (33, 29)),
        (FULL_CLASS, "GET|memberProperties|1||kotlin.collections.Collection", (33, 59), (36, 29)),
        (FULL_CLASS, "GET|memberFunctions|0||kotlin.collections.Collection", (35, 76)),
    ], [
        ("KClass", "GET|members|0||kotlin.collections.Collection", (31, 27), (34, 29), (36, 65)),
        (FULL_CLASS, "GET|declaredMemberExtensionProperties|1||kotlin.collections.Collection", (32, 72)),
        (FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (34, 59)),
    ]),
    "stamp-methods": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (29, 27), (46, 47)),
    ], [
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (30, 40), (36, 27), (46, 57)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (38, 16)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (46, 25)),
        ("KCallable", "GET|isAbstract|0||kotlin.Boolean", (48, 17)),
        ("KCallable", "GET|isOpen|0||kotlin.Boolean", (48, 52)),
        ("KCallable", "GET|isFinal|0||kotlin.Boolean", (48, 83)),
    ]),
    "parcel-rates": source_contract([
        ("KClass", "GET|constructors|0||kotlin.collections.Collection", (34, 33)),
        ("KCallable", "GET|name|0||kotlin.String", (42, 53)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (42, 33)),
    ], [
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (35, 40), (43, 32)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (37, 37), (39, 24), (45, 25), (47, 32)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (40, 25), (41, 27), (46, 24)),
        ("KClass", "GET|constructors|0||kotlin.collections.Collection", (67, 23)),
    ]),
    "stock-levels": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (23, 52)),
    ], [
        ("KClass", "GET|members|0||kotlin.collections.Collection", (23, 26)),
        ("KProperty", "GET|getter|0||kotlin.reflect.KProperty.Getter", (24, 25)),
        ("KMutableProperty", "GET|setter|0||kotlin.reflect.KMutableProperty.Setter", (25, 26)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (26, 34), (38, 32)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (29, 11), (38, 14)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (30, 24), (32, 15)),
    ]),
    "dispatch-orders": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (32, 42)),
    ], [
        ("KClass", "GET|members|0||kotlin.collections.Collection", (32, 22)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (33, 44)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (36, 42)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (37, 44), (38, 22), (39, 21), (40, 21)),
    ]),
    "depot-routes": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (29, 49)),
        ("KParameter", "GET|type|0||kotlin.reflect.KType", (31, 43)),
        ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (31, 48)),
    ], [
        ("KClass", "GET|members|0||kotlin.collections.Collection", (29, 23)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (30, 28)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (32, 24)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (33, 23)),
    ]),
    "courier-calls": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (31, 53), (66, 47), (96, 43)),
        ("KParameter", "GET|annotations|0||kotlin.collections.List", (98, 23)),
        ("KParameter", "GET|name|0||kotlin.String", (101, 20)),
        ("KParameter", "GET|type|0||kotlin.reflect.KType", (33, 40), (34, 39)),
        ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (33, 45), (34, 44)),
    ], [
        ("KClass", "GET|members|0||kotlin.collections.Collection", (31, 27), (66, 27), (96, 23)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (32, 32), (67, 36), (97, 32)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (36, 31), (73, 19), (99, 22)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (37, 24), (69, 26), (100, 23)),
    ]),
    "job-index": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (16, 38), (17, 38)),
        ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (18, 39)),
        ("KClass", "GET|simpleName|0||kotlin.String", (19, 26)),
        ("KClass", "GET|constructors|0||kotlin.collections.Collection", (25, 34), (26, 31)),
        (FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (27, 36)),
        (FULL_CLASS, "GET|declaredMemberProperties|1||kotlin.collections.Collection", (28, 34)),
        ("KClass", "GET|supertypes|0||kotlin.collections.List", (29, 35)),
        (FULL_CLASS, "GET|superclasses|0||kotlin.collections.List", (30, 34)),
    ], []),
    "market-local": MARKET_READER,
    "market-refresh": MARKET_READER,
    "offer-page": source_contract([], [
        ("KCallable", "GET|annotations|0||kotlin.collections.List", (27, 22), (29, 32)),
    ]),
    "invoice-defaults": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (36, 53)),
    ], [
        ("KCallable", "GET|annotations|0||kotlin.collections.List", (18, 22), (20, 31), (22, 31)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (36, 33)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (37, 48)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (38, 24)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (39, 26), (40, 25)),
    ]),
    "flag-board": source_contract([
        ("KParameter", "GET|type|0||kotlin.reflect.KType", (17, 24)),
        ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (17, 29), (18, 39)),
        ("KParameter", "GET|annotations|0||kotlin.collections.List", (19, 62)),
    ], [
        ("KClass", "GET|members|0||kotlin.collections.Collection", (13, 31)),
        ("KProperty", "GET|getter|0||kotlin.reflect.KProperty.Getter", (15, 25)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (16, 27)),
        ("KCallable", "GET|returnType|0||kotlin.reflect.KType", (18, 28)),
        ("KCallable", "GET|annotations|0||kotlin.collections.List", (19, 31)),
    ]),
    "transfers": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (12, 52)),
        ("KParameter", "GET|type|0||kotlin.reflect.KType", (15, 29)),
        ("KType", "GET|arguments|0||kotlin.collections.List", (15, 34)),
        ("KTypeProjection", "GET|type|0||kotlin.reflect.KType", (15, 53)),
        ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (15, 59)),
        ("KParameter", "GET|annotations|0||kotlin.collections.List", (21, 55)),
    ], [
        ("KClass", "GET|members|0||kotlin.collections.Collection", (12, 32)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (14, 28)),
        ("KCallable", "GET|annotations|0||kotlin.collections.List", (21, 21)),
        ("KCallable", "GET|isAbstract|0||kotlin.Boolean", (21, 82)),
    ]),
    "stock": source_contract([
        ("KProperty0", "FUNCTION|get|0||*", (27, 25), (27, 40), (33, 27), (33, 43)),
    ], [
        ("KProperty0", "GET|getter|0||kotlin.reflect.KProperty0.Getter", (28, 30), (29, 27), (30, 38), (34, 28), (35, 30)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (28, 37), (29, 34), (30, 45), (34, 35), (35, 37)),
    ]),
    "parcel-order": source_contract([], [
        ("KCallable", "GET|annotations|0||kotlin.collections.List", (26, 22), (28, 29)),
    ]),
    "hub-upgrade": source_contract([
        ("KClass", "GET|annotations|0||kotlin.collections.List", (23, 31), (25, 28), (26, 30)),
    ], []),
    "supplier-types": source_contract([
        ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (12, 22)),
        ("KClass", "GET|simpleName|0||kotlin.String", (12, 49)),
        ("KType", "GET|arguments|0||kotlin.collections.List", (13, 25)),
        ("KTypeProjection", "GET|type|0||kotlin.reflect.KType", (13, 51)),
        ("KType", "GET|isMarkedNullable|0||kotlin.Boolean", (14, 39)),
        ("KCallable", "GET|name|0||kotlin.String", (18, 45), (19, 29)),
    ], [
        ("KClass", "GET|members|0||kotlin.collections.Collection", (18, 25)),
        ("KCallable", "GET|returnType|0||kotlin.reflect.KType", (19, 45)),
    ]),
    "freight": source_contract([
        ("KClass", "GET|simpleName|0||kotlin.String", (8, 32)),
        (FULL_CLASS, "GET|companionObject|0||kotlin.reflect.KClass", (9, 34)),
        (FULL_CLASS, "GET|memberFunctions|0||kotlin.collections.Collection", (11, 34)),
        (FULL_CLASS, "GET|memberProperties|1||kotlin.collections.Collection", (13, 31)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (15, 31), (16, 34)),
        ("KCallable", "GET|name|0||kotlin.String", (11, 61), (13, 57), (15, 50), (16, 53)),
    ], []),
    "manifests": source_contract([
        ("KParameter", "GET|isOptional|0||kotlin.Boolean", (24, 34)),
    ], [
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (23, 22), (42, 41)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (26, 14), (32, 23), (36, 14), (42, 23)),
    ]),
    "published-types": source_contract([], [
        ("KProperty0", "GET|getter|0||kotlin.reflect.KProperty0.Getter", (21, 27)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (22, 24)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (24, 24)),
    ]),
    "admissions": source_contract([], [
        ("KCallable", "GET|annotations|0||kotlin.collections.List", (29, 26)),
        ("KClass", "GET|constructors|0||kotlin.collections.Collection", (32, 33)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (30, 26), (32, 55), (33, 21)),
    ]),
    "delivery-labels": source_contract([], [
        ("KClass", "GET|annotations|0||kotlin.collections.List", (13, 43)),
    ]),
    "shelf": source_contract([], [
        ("KProperty0", "GET|getter|0||kotlin.reflect.KProperty0.Getter", (28, 31), (30, 30), (34, 29)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (29, 25), (31, 28), (35, 25)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (32, 23), (33, 41)),
    ]),
    "mixer": source_contract([], [
        ("KProperty", "GET|isConst|0||kotlin.Boolean", (16, 57)),
        ("KProperty", "GET|isLateinit|0||kotlin.Boolean", (16, 77)),
        ("KMutableProperty", "GET|setter|0||kotlin.reflect.KMutableProperty.Setter", (19, 11)),
        ("KProperty", "GET|getter|0||kotlin.reflect.KProperty.Getter", (20, 18)),
        ("KMutableProperty1", "GET|setter|0||kotlin.reflect.KMutableProperty1.Setter", (24, 11)),
        ("KProperty1", "GET|getter|0||kotlin.reflect.KProperty1.Getter", (25, 18)),
        ("KMutableProperty0", "GET|setter|0||kotlin.reflect.KMutableProperty0.Setter", (29, 11)),
        ("KProperty0", "GET|getter|0||kotlin.reflect.KProperty0.Getter", (30, 18)),
        ("KFunction", "GET|isOperator|0||kotlin.Boolean", (34, 15)),
        ("KFunction", "GET|isInfix|0||kotlin.Boolean", (34, 36)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (19, 18), (20, 25), (24, 18), (25, 25),
         (29, 18), (30, 25), (34, 54)),
    ]),
    "array-bounds": source_contract([
        ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (14, 37), (24, 86)),
        ("KCallable", "GET|name|0||kotlin.String", (17, 43)),
        ("KTypeParameter", "GET|upperBounds|0||kotlin.collections.List", (19, 23)),
        ("KParameter", "GET|type|0||kotlin.reflect.KType", (20, 46)),
        ("KType", "GET|arguments|0||kotlin.collections.List", (22, 29), (23, 61)),
        ("KTypeProjection", "GET|type|0||kotlin.reflect.KType", (22, 48), (23, 80)),
    ], [
        ("KClass", "GET|members|0||kotlin.collections.Collection", (17, 23)),
        ("KCallable", "GET|typeParameters|0||kotlin.collections.List", (18, 24)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (20, 28)),
        ("KCallable", "GET|returnType|0||kotlin.reflect.KType", (21, 25)),
    ]),
    "transit-labels": source_contract([
        ("KClass", "GET|annotations|0||kotlin.collections.List", (28, 34)),
    ], []),
    "dispatch-views": source_contract([
        ("KClass", "GET|objectInstance|0||*", (12, 33), (13, 32)),
    ], [
        ("KProperty1", "GET|getter|0||kotlin.reflect.KProperty1.Getter", (14, 65)),
        (callable_views("KProperty1.Getter", "KProperty.Getter", "KFunction"),
         "FUNCTION|call|0|kotlin.Array...|*", (17, 22)),
        (callable_views("KFunction"), "FUNCTION|call|0|kotlin.Array...|*", (18, 27)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (19, 26)),
    ]),
    "pickup": source_contract([
        ("KClass", "GET|simpleName|0||kotlin.String", (7, 34), (17, 52)),
        ("KClass", "GET|isFinal|0||kotlin.Boolean", (8, 31), (16, 41)),
        (FULL_CLASS, "GET|companionObject|0||kotlin.reflect.KClass", (10, 30)),
        (FULL_CLASS, "GET|companionObjectInstance|0||kotlin.Any", (12, 30), (14, 32)),
    ], []),
    "product": source_contract([
        ("KClass", "GET|annotations|0||kotlin.collections.List", (12, 35)),
        ("KClass", "GET|isFinal|0||kotlin.Boolean", (13, 36)),
    ], []),
    "store-providers": source_contract([
        ("KClass", "GET|simpleName|0||kotlin.String", (37, 63), (41, 32)),
        ("KClass", "GET|isFinal|0||kotlin.Boolean", (47, 43)),
    ], [
        (FULL_CLASS, "GET|companionObject|0||kotlin.reflect.KClass", (37, 46)),
        (FULL_CLASS, "GET|companionObjectInstance|0||kotlin.Any", (38, 46)),
    ]),
    "release-parents": source_contract([
        ("KClass", "GET|simpleName|0||kotlin.String", (12, 35), (16, 28)),
        ("KClass", "GET|isFinal|0||kotlin.Boolean", (18, 33)),
        ("KCallable", "GET|name|0||kotlin.String", (22, 52)),
    ], [
        (FULL_CLASS, "GET|allSuperclasses|0||kotlin.collections.Collection", (12, 10)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (22, 32)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (22, 69)),
        ("KClass", "GET|isFinal|0||kotlin.Boolean", (23, 32), (26, 28)),
        ("KClass", "GET|isData|0||kotlin.Boolean", (26, 15)),
        ("KClass", "GET|isAbstract|0||kotlin.Boolean", (26, 42)),
    ]),
    "static-orders": source_contract([
        ("KClass", "GET|constructors|0||kotlin.collections.Collection", (57, 33)),
    ], [
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (43, 24)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (45, 25)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (60, 16), (66, 24)),
    ]),
    "release-marks": source_contract([
        ("KClass", "GET|members|0||kotlin.collections.Collection", (25, 30), (26, 29)),
        ("KCallable", "GET|name|0||kotlin.String", (25, 50), (26, 49)),
        ("KParameter", "GET|annotations|0||kotlin.collections.List", (34, 43), (37, 41)),
    ], [
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (27, 20), (28, 10)),
        ("KProperty0", "GET|getter|0||kotlin.reflect.KProperty0.Getter", (29, 30)),
        ("KMutableProperty0", "GET|setter|0||kotlin.reflect.KMutableProperty0.Setter", (30, 33)),
        ("KCallable", "GET|annotations|0||kotlin.collections.List", (32, 24), (36, 23)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (34, 23), (37, 23)),
    ]),
    "service-discovery": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (38, 66), (38, 92)),
        ("KClass", "GET|simpleName|0||kotlin.String", (39, 68), (43, 31), (50, 52)),
        ("KClass", "FUNCTION|isInstance|0|kotlin.Any|kotlin.Boolean", (44, 29)),
        ("KClass", "GET|isFinal|0||kotlin.Boolean", (46, 30)),
        (FULL_CLASS, "GET|companionObject|0||kotlin.reflect.KClass", (50, 35)),
    ], [
        ("KClass", "GET|members|0||kotlin.collections.Collection", (38, 46)),
        (FULL_CLASS, "FUNCTION|createInstance|1||*", (39, 44)),
    ]),
    "post-arguments": source_contract([
        ("KParameter", "GET|annotations|0||kotlin.collections.List", (23, 29), (25, 26), (26, 26)),
    ], [
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (19, 24)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (21, 24)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (27, 28)),
    ]),
    "enum-layers": source_contract([
        ("KClass", "GET|annotations|0||kotlin.collections.List", (48, 34)),
    ], [
        ("KCallable", "GET|annotations|0||kotlin.collections.List", (52, 32)),
    ]),
    "gate-settings": source_contract([], [
        ("KProperty0", "GET|getter|0||kotlin.reflect.KProperty0.Getter", (51, 27)),
        ("KCallable", "GET|annotations|0||kotlin.collections.List", (51, 34), (93, 23)),
        ("KMutableProperty0", "GET|setter|0||kotlin.reflect.KMutableProperty0.Setter", (89, 11)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (89, 18)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (91, 23)),
    ]),
    "station-labels": source_contract([
        ("KProperty0", "FUNCTION|get|0||*", (75, 26)),
    ], [
        ("KProperty0", "GET|getter|0||kotlin.reflect.KProperty0.Getter", (76, 26)),
        ("KCallable", "GET|annotations|0||kotlin.collections.List", (76, 33)),
    ]),
    "batch-fields": source_contract([
        ("KProperty0", "FUNCTION|get|0||*", (23, 28), (28, 66)),
    ], [
        ("KProperty0", "GET|getter|0||kotlin.reflect.KProperty0.Getter", (23, 46), (24, 23), (27, 31)),
        ("KCallable", "GET|annotations|0||kotlin.collections.List", (23, 53), (24, 30), (26, 31), (27, 38)),
    ]),
    "mail-annotations": source_contract([
        ("KClass", "GET|constructors|0||kotlin.collections.Collection", (44, 30)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (46, 29), (47, 30)),
        ("KCallable", "GET|name|0||kotlin.String", (46, 49), (47, 50)),
        ("KParameter", "GET|annotations|0||kotlin.collections.List", (55, 44), (59, 40)),
    ], [
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (44, 52), (48, 21), (49, 23), (57, 12), (57, 24)),
        ("KProperty0", "GET|getter|0||kotlin.reflect.KProperty0.Getter", (50, 31)),
        ("KMutableProperty0", "GET|setter|0||kotlin.reflect.KMutableProperty0.Setter", (51, 32)),
        ("KCallable", "GET|annotations|0||kotlin.collections.List", (53, 23), (58, 24)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (55, 24), (59, 22)),
    ]),
    "delivery-draft": source_contract([
        ("KClass", "GET|constructors|0||kotlin.collections.Collection", (33, 31)),
        ("KCallable", "GET|name|0||kotlin.String", (34, 49)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (34, 29)),
    ], [
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (35, 30), (36, 37)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (41, 70), (44, 14)),
    ]),
    "revoked-defaults": source_contract([], [
        (FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (17, 33)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (18, 39)),
        (JVM_CALLABLE, "GET|isAccessible|0||kotlin.Boolean", (20, 25), (23, 26), (25, 24)),
        (JVM_CALLABLE, "SET|isAccessible|0|kotlin.Boolean|kotlin.Unit", (21, 12), (24, 12)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (22, 24), (29, 16)),
    ], [
        ("full.IllegalCallableAccessException", "GET|cause|0||kotlin.Throwable", (33, 23)),
    ]),
    "ledger-totals": source_contract([
        (FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (33, 32), (35, 31)),
    ], [
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (44, 25)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (45, 23)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (46, 25)),
    ]),
    "java-bounds": source_contract([
        ("KTypeParameter", "GET|upperBounds|0||kotlin.collections.List", (10, 26)),
        ("KType", "GET|arguments|0||kotlin.collections.List", (11, 26)),
        ("KParameter", "GET|type|0||kotlin.reflect.KType", (12, 38)),
        ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (13, 21), (14, 27), (14, 59), (23, 38)),
        ("KTypeProjection", "GET|variance|0||kotlin.reflect.KVariance", (13, 65)),
        ("KTypeProjection", "GET|type|0||kotlin.reflect.KType", (14, 21)),
        ("KCallable", "GET|name|0||kotlin.String", (19, 57)),
    ], [
        ("KCallable", "GET|typeParameters|0||kotlin.collections.List", (9, 27), (23, 59)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (12, 24)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (19, 32)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (22, 24)),
        ("KCallable", "GET|returnType|0||kotlin.reflect.KType", (23, 27)),
    ]),
    "numeric-slots": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (28, 57)),
    ], [
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (19, 31)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (20, 14)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (21, 17)),
        ("KClass", "GET|members|0||kotlin.collections.Collection", (28, 32)),
    ]),
    "packet-edges": source_contract([
        ("KClass", "GET|simpleName|0||kotlin.String", (22, 27)),
        ("KTypeParameter", "GET|name|0||kotlin.String", (23, 32)),
        ("KType", "GET|arguments|0||kotlin.collections.List", (25, 28)),
        ("KTypeProjection", "GET|type|0||kotlin.reflect.KType", (26, 96)),
        ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (27, 21)),
        ("KType", "GET|isMarkedNullable|0||kotlin.Boolean", (27, 52)),
        (FULL_CLASS, "GET|superclasses|0||kotlin.collections.List", (36, 36), (37, 41)),
        (FULL_CLASS, "GET|allSupertypes|0||kotlin.collections.Collection", (38, 43)),
        (FULL_CLASS, "GET|allSuperclasses|0||kotlin.collections.Collection", (39, 38)),
    ], [
        ("KClass", "GET|supertypes|0||kotlin.collections.List", (35, 38)),
        ("KClass", "GET|nestedClasses|0||kotlin.collections.Collection", (40, 38)),
        ("KClass", "GET|sealedSubclasses|0||kotlin.collections.List", (41, 37)),
    ]),
    "commands": source_contract([
        (FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (14, 29)),
        ("KCallable", "GET|name|0||kotlin.String", (14, 62)),
        ("KClass", "GET|simpleName|0||kotlin.String", (19, 32)),
    ], []),
    "published-defaults": source_contract([
        ("KClass", "GET|annotations|0||kotlin.collections.List", (14, 33), (15, 36), (16, 33), (17, 30), (18, 34)),
    ], []),
    "feature-flags": source_contract([
        ("KClass", "GET|annotations|0||kotlin.collections.List", (27, 33), (29, 35)),
        (FULL_CLASS, "FUNCTION|createInstance|1||*", (30, 35), (32, 25)),
    ], [
        (FULL_ELEMENT, "FUNCTION|findAnnotations|1||kotlin.collections.List", (24, 46)),
        (FULL_ELEMENT, "FUNCTION|findAnnotation|1||*", (28, 32)),
    ]),
    "schema-update": source_contract([
        ("KClass", "GET|annotations|0||kotlin.collections.List", (18, 36), (19, 31), (20, 33)),
    ], []),
    "message-formats": source_contract([
        ("KClass", "GET|annotations|0||kotlin.collections.List", (18, 33), (19, 31), (20, 32)),
    ], []),
    "ticket-sales": source_contract([
        ("KClass", "GET|constructors|0||kotlin.collections.Collection", (31, 33)),
        (FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (38, 32)),
    ], [
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (43, 25)),
        ("KClass", "GET|constructors|0||kotlin.collections.Collection", (86, 23)),
    ]),
    "live-policy": source_contract([
        ("KClass", "GET|annotations|0||kotlin.collections.List", (14, 33), (17, 36), (18, 33)),
    ], []),
    "route-contract": source_contract([], [
        ("KClass", "GET|annotations|0||kotlin.collections.List", (20, 24)),
    ]),
    "job-binding": source_contract(
        [(FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (35, 38))],
        [("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (38, 30))],
    ),
    "print-registry": source_contract([], []),
    "ticket-keys": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (38, 46), (40, 29), (41, 16), (42, 44)),
    ], [
        (FULL_CLASS, "GET|declaredMembers|0||kotlin.collections.Collection", (37, 25)),
        ("KClass", "GET|constructors|0||kotlin.collections.Collection", (37, 49), (47, 23)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (44, 90), (45, 41), (46, 41), (47, 45)),
    ]),
    "catalog-keys": source_contract([], []),
    "generic-registry": source_contract([], []),
    "factory-keys": source_contract(
        [(DSL, "FUNCTION|constructor|2||*", (19, 71), (20, 76), (21, 76))],
        [(DSL, "FUNCTION|constructor|2||*", (22, 74), (29, 17))],
        [(("JAVA", "java.lang.reflect.Constructor", "java.lang.reflect.Constructor"),
          "FUNCTION|getParameterTypes|0||kotlin.Array", (25, 16))],
    ),
    "source-keys": source_contract([], []),
    "facade-keys": source_contract([], []),
    "publish-order": source_contract([], [
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (22, 26), (23, 25), (24, 23), (25, 24)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (23, 43), (25, 43)),
    ]),
    "defaults": source_contract([
        ("KClass", "GET|annotations|0||kotlin.collections.List", (35, 28)),
        ("KCallable", "GET|name|0||kotlin.String", (43, 57), (46, 49), (60, 51)),
        ("KClass", "GET|visibility|0||kotlin.reflect.KVisibility", (47, 89)),
        ("KClass", "GET|qualifiedName|0||kotlin.String", (48, 23)),
    ], [
        (FULL_CLASS, "GET|staticFunctions|0||kotlin.collections.Collection", (43, 24), (60, 23)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (44, 43), (45, 48)),
        (FULL_CLASS, "GET|staticProperties|0||kotlin.collections.Collection", (46, 23)),
    ]),
    "nested-defaults": source_contract(
        [("KClass", "GET|annotations|0||kotlin.collections.List", (15, 36), (16, 33), (18, 34))],
        [("KClass", "GET|annotations|0||kotlin.collections.List", (14, 33), (17, 30))],
    ),
    "creator-rows": source_contract(
        [
            (FULL_CLASS, "FUNCTION|createInstance|1||*", (9, 22), (10, 25), (11, 23), (12, 26), (13, 22)),
            (FULL_CLASS, "GET|primaryConstructor|1||kotlin.reflect.KFunction", (21, 25)),
            ("KClass", "GET|simpleName|0||kotlin.String", (24, 57), (26, 42), (27, 40), (28, 43)),
            (FULL_CLASS, "GET|companionObject|0||kotlin.reflect.KClass", (26, 25), (28, 26)),
        ],
        [
            ("KClass", "GET|constructors|0||kotlin.collections.Collection", (16, 25), (17, 23), (18, 22)),
            ("KCallable", "GET|visibility|0||kotlin.reflect.KVisibility", (21, 45), (22, 43)),
            (FULL_CLASS, "GET|primaryConstructor|1||kotlin.reflect.KFunction", (22, 23)),
            ("KClass", "GET|nestedClasses|0||kotlin.collections.Collection", (24, 34)),
            (FULL_CLASS, "GET|companionObject|0||kotlin.reflect.KClass", (27, 23)),
            (FULL_CLASS, "FUNCTION|createInstance|1||*", (31, 26)),
        ],
    ),
    "static-receiver": source_contract(
        [(FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (15, 31))],
        [
            ("KCallable", "GET|parameters|0||kotlin.collections.List", (16, 28)),
            ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (17, 26)),
            ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (18, 28), (22, 36)),
        ],
    ),
    "unindexed-members": source_contract(
        [
            ("KCallable", "GET|name|0||kotlin.String", (30, 69), (37, 55)),
            (FULL_CLASS, "GET|declaredMemberProperties|1||kotlin.collections.Collection", (33, 39)),
            (FULL_CLASS, "GET|declaredMemberExtensionProperties|1||kotlin.collections.Collection", (34, 43)),
            (FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (35, 40)),
            ("KClass", "GET|constructors|0||kotlin.collections.Collection", (36, 46), (37, 33)),
        ],
        [(FULL_CLASS, "GET|memberProperties|1||kotlin.collections.Collection", (38, 40), (39, 43))],
    ),
    "annotation-keys": source_contract(
        [("KClass", "GET|annotations|0||kotlin.collections.List", (43, 31))],
        [("KClass", "GET|annotations|0||kotlin.collections.List", (23, 45))],
    ),
    "command-factory": source_contract([
        (DSL, "FUNCTION|annotatedWith|0|kotlin.reflect.KClass|kotlin.collections.List", (13, 67)),
        (DSL, "FUNCTION|subtypesOf|1|kotlin.reflect.KClass|kotlin.collections.List", (14, 77)),
        (DSL, "FUNCTION|findClass|0|kotlin.String|kotlin.reflect.KClass", (15, 60)),
        (DSL, "FUNCTION|classOf|1||kotlin.reflect.KClass", (16, 58)),
        (DSL, "FUNCTION|constructor|2||*", (19, 79)),
        (DSL, "FUNCTION|createInstance|1||*", (21, 54)),
    ], [
        (DSL, "FUNCTION|createInstance|1|kotlin.collections.Map|*", (22, 68)),
        (DSL, "FUNCTION|createInstance|1|kotlin.Function1|*", (28, 20)),
    ]),
    "marker-edges": source_contract(
        [
            ("KCallable", "GET|name|0||kotlin.String", (34, 69)),
            (FULL_CLASS, "GET|memberProperties|1||kotlin.collections.Collection", (37, 36), (39, 42)),
            (FULL_CLASS, "GET|memberFunctions|0||kotlin.collections.Collection", (38, 40)),
        ],
        [
            (FULL_CLASS, "GET|memberFunctions|0||kotlin.collections.Collection", (40, 42), (42, 40)),
            (FULL_CLASS, "GET|memberProperties|1||kotlin.collections.Collection", (41, 46)),
        ],
    ),
    "detached-rows": source_contract(
        [
            ("KCallable", "GET|name|0||kotlin.String", (44, 69)),
            (FULL_CLASS, "GET|memberFunctions|0||kotlin.collections.Collection", (47, 40)),
            (FULL_CLASS, "GET|memberProperties|1||kotlin.collections.Collection", (48, 40)),
        ],
        [
            (FULL_CLASS, "GET|memberFunctions|0||kotlin.collections.Collection", (49, 40), (50, 43)),
            (FULL_CLASS, "GET|memberProperties|1||kotlin.collections.Collection", (51, 36), (52, 40), (53, 39)),
        ],
    ),
    "origin-queries": source_contract(
        [
            ("KCallable", "GET|name|0||kotlin.String", (14, 25)),
            ("KProperty1", "FUNCTION|get|0|*|*", (14, 41)),
            (FULL_CLASS, "GET|memberProperties|1||kotlin.collections.Collection", (17, 45), (18, 51)),
            (FULL_CLASS, "GET|declaredMemberProperties|1||kotlin.collections.Collection", (20, 55)),
        ],
        [(FULL_CLASS, "GET|memberProperties|1||kotlin.collections.Collection", (19, 56), (21, 49))],
    ),
    "access-grants": source_contract(
        [("KCallable", "GET|name|0||kotlin.String", (37, 21))],
        [
            ("KProperty", "GET|getter|0||kotlin.reflect.KProperty.Getter", (21, 45)),
            ("KMutableProperty", "GET|setter|0||kotlin.reflect.KMutableProperty.Setter", (21, 62)),
            (JVM_CALLABLE, "GET|isAccessible|0||kotlin.Boolean", (22, 64)),
            (JVM_CALLABLE, "SET|isAccessible|0|kotlin.Boolean|kotlin.Unit", (27, 18), (29, 18), (31, 18), (33, 18)),
            ("KCallable", "GET|visibility|0||kotlin.reflect.KVisibility", (36, 39), (45, 40)),
            ("KClass", "GET|constructors|0||kotlin.collections.Collection", (44, 74)),
            (FULL_CLASS, "GET|declaredMemberProperties|1||kotlin.collections.Collection", (40, 45)),
        ],
    ),
    "intersections": source_contract(
        [("KCallable", "GET|name|0||kotlin.String", (22, 18), (25, 15))],
        [
            ("KClass", "GET|members|0||kotlin.collections.Collection", (20, 58)),
            ("KFunction", "GET|isOperator|0||kotlin.Boolean", (24, 29)),
            ("KFunction", "GET|isInfix|0||kotlin.Boolean", (24, 65)),
            ("KCallable", "GET|visibility|0||kotlin.reflect.KVisibility", (25, 26)),
            ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (25, 50)),
        ],
    ),
    "exact-lookup": source_contract(
        [
            ("KClass", "GET|members|0||kotlin.collections.Collection", (16, 29), (17, 29), (18, 32)),
            ("KCallable", "GET|name|0||kotlin.String", (16, 49), (17, 59), (18, 52), (20, 42),
             (20, 61), (26, 22), (27, 12), (30, 30)),
        ],
        [
            ("KClass", "GET|members|0||kotlin.collections.Collection", (20, 22), (25, 31)),
            ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (29, 37), (29, 59), (29, 82)),
        ],
    ),
    "facades": source_contract(
        [
            (DSL, "FUNCTION|topLevelFunctions|0||kotlin.collections.List", (11, 39)),
            ("KCallable", "GET|name|0||kotlin.String", (12, 39)),
        ],
        [
            (LITE_JVM, "GET|kotlinPackage|1||kotlinx.reflect.lite.KPackage", (7, 63)),
            (("LITE", LITE + ".KPackage", LITE + ".KPackage"), "GET|members|0||kotlin.collections.Collection", (7, 77)),
            (("LITE", LITE + ".KCallable", LITE + ".KCallable"), "GET|name|0||kotlin.String", (7, 94)),
        ],
        [(("JAVA", "java.lang.Class", ""), "FUNCTION|forName|0|kotlin.String|java.lang.Class", (7, 35))],
    ),
    "accessors": source_contract(
        [
            (FULL_CLASS, "GET|declaredMemberProperties|1||kotlin.collections.Collection", (27, 33)),
            ("KCallable", "GET|name|0||kotlin.String", (27, 75), (46, 64)),
            ("KProperty1", "FUNCTION|get|0|*|*", (37, 25), (42, 25)),
            (FULL_CLASS, "GET|declaredMemberExtensionProperties|1||kotlin.collections.Collection", (43, 32)),
        ],
        [
            ("KMutableProperty", "GET|setter|0||kotlin.reflect.KMutableProperty.Setter", (29, 24), (44, 11)),
            (JVM_CALLABLE, "GET|isAccessible|0||kotlin.Boolean", (30, 25), (47, 52)),
            (JVM_CALLABLE, "SET|isAccessible|0|kotlin.Boolean|kotlin.Unit", (31, 12), (34, 12), (36, 12), (39, 14)),
            ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (32, 12), (33, 29), (44, 18), (45, 30)),
            ("KProperty", "GET|getter|0||kotlin.reflect.KProperty.Getter", (33, 22), (45, 23)),
            ("KProperty1", "FUNCTION|getDelegate|0|*|kotlin.Any", (40, 29)),
            ("KProperty", "GET|isLateinit|0||kotlin.Boolean", (46, 42)),
        ],
    ),
    "binary-layout": SHEET_READER,
    "indexed-layout": SHEET_READER,
    "handles": source_contract(
        [
            ("KProperty1", "FUNCTION|get|0|*|*", (21, 87), (22, 86), (30, 47)),
            (FULL_CLASS, "GET|declaredMemberProperties|1||kotlin.collections.Collection", (26, 31)),
            ("KCallable", "GET|name|0||kotlin.String", (26, 73), (33, 51)),
            ("KClass", "GET|members|0||kotlin.collections.Collection", (33, 31)),
        ],
        [
            ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (32, 25)),
            (JVM_CALLABLE, "GET|isAccessible|0||kotlin.Boolean", (34, 25), (39, 24)),
            (JVM_CALLABLE, "SET|isAccessible|0|kotlin.Boolean|kotlin.Unit", (35, 12), (38, 12)),
            ("KCallable", "GET|parameters|0||kotlin.collections.List", (36, 53)),
            (FULL_CALLABLE, "FUNCTION|callSuspendBy|1|kotlin.collections.Map|*|true", (36, 26)),
            (FULL_CALLABLE, "FUNCTION|callSuspend|1|kotlin.Array...|*|true", (37, 25)),
        ],
    ),
    "lite": source_contract([
        (LITE_JVM, "GET|kotlin|1||kotlinx.reflect.lite.KClass", (9, 34)),
        (("LITE", LITE + ".KClass", LITE + ".KClass"), "GET|isData|0||kotlin.Boolean", (9, 41)),
    ], []),
    "module": source_contract(
        [
            ("KClass", "GET|constructors|0||kotlin.collections.Collection", (12, 42)),
            (*TYPE_OF, (13, 13)),
            ("KParameter", "GET|type|0||kotlin.reflect.KType", (13, 65)),
            (DSL, "FUNCTION|constructor|2||*", (17, 17), (23, 48)),
            ("KClass", "GET|annotations|0||kotlin.collections.List", (24, 31)),
            ("KClass", "GET|nestedClasses|0||kotlin.collections.Collection", (25, 30)),
            ("KClass", "GET|simpleName|0||kotlin.String", (25, 60), (26, 63)),
            ("KClass", "GET|sealedSubclasses|0||kotlin.collections.List", (26, 30)),
            (FULL_CLASS, "GET|memberProperties|1||kotlin.collections.Collection", (27, 36)),
            ("KProperty1", "FUNCTION|get|0|*|*", (27, 62)),
        ],
        [
            ("KCallable", "GET|parameters|0||kotlin.collections.List", (13, 45)),
            (*SUBTYPE, (13, 30)),
        ],
    ),
    "hierarchy": source_contract(
        [
            ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (25, 45)),
            ("KClass", "GET|simpleName|0||kotlin.String", (26, 36), (35, 73)),
            ("KTypeParameter", "GET|name|0||kotlin.String", (27, 41)),
            ("KType", "GET|arguments|0||kotlin.collections.List", (30, 30), (31, 14)),
            ("KTypeProjection", "GET|type|0||kotlin.reflect.KType", (31, 57)),
            ("KType", "GET|isMarkedNullable|0||kotlin.Boolean", (32, 42)),
            (FULL_CLASS, "GET|allSupertypes|0||kotlin.collections.Collection", (41, 33)),
            (FULL_CLASS, "GET|superclasses|0||kotlin.collections.List", (43, 38), (45, 40)),
            (FULL_CLASS, "GET|allSuperclasses|0||kotlin.collections.Collection", (44, 35)),
            ("KClass", "GET|sealedSubclasses|0||kotlin.collections.List", (46, 36)),
            ("KClass", "GET|nestedClasses|0||kotlin.collections.Collection", (47, 37)),
            (*TYPE_OF, (48, 22), (48, 51)),
        ],
        [
            (FULL_CLASS, "GET|allSupertypes|0||kotlin.collections.Collection", (37, 45)),
            ("KClass", "GET|supertypes|0||kotlin.collections.List", (40, 34)),
            (*SUBTYPE, (48, 39)),
        ],
    ),
    "migration": (MIGRATION, MIGRATION_WARNINGS),
    "owned": (OWNED, []),
    "collection-views": source_contract(
        [
            ("KCallable", "GET|name|0||kotlin.String", (25, 66)),
            ("KParameter", "GET|kind|0||kotlin.reflect.KParameter.Kind", (28, 37)),
            ("KParameter", "GET|type|0||kotlin.reflect.KType", (28, 78)),
            ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (35, 15), (35, 31), (42, 26), (45, 32)),
            ("KClass", "GET|simpleName|0||kotlin.String", (42, 53)),
            ("KType", "GET|arguments|0||kotlin.collections.List", (36, 15), (36, 30), (43, 30)),
            ("KTypeProjection", "GET|type|0||kotlin.reflect.KType", (44, 25)),
            ("KType", "GET|isMarkedNullable|0||kotlin.Boolean", (45, 70), (47, 38)),
            (*TYPE_OF, (50, 45), (51, 47)),
        ],
        [
            (FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (25, 25)),
            ("KClass", "GET|typeParameters|0||kotlin.collections.List", (26, 25)),
            ("KCallable", "GET|parameters|0||kotlin.collections.List", (28, 14)),
            ("KCallable", "GET|returnType|0||kotlin.reflect.KType", (28, 92)),
        ],
    ),
    "java-arrays": source_contract(
        [
            ("KType", "GET|arguments|0||kotlin.collections.List", (11, 25)),
            ("KTypeProjection", "GET|variance|0||kotlin.reflect.KVariance", (12, 33)),
            ("KTypeProjection", "GET|type|0||kotlin.reflect.KType", (18, 31)),
            ("KCallable", "GET|name|0||kotlin.String", (22, 59), (63, 42)),
            ("KParameter", "GET|type|0||kotlin.reflect.KType", (31, 42)),
            ("KTypeParameter", "GET|upperBounds|0||kotlin.collections.List", (35, 68)),
            ("KParameter", "GET|isVararg|0||kotlin.Boolean", (36, 40)),
        ],
        [
            ("KClass", "GET|members|0||kotlin.collections.Collection", (22, 34), (61, 25)),
            ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (25, 25)),
            ("KCallable", "GET|parameters|0||kotlin.collections.List", (31, 24), (36, 22)),
            ("KCallable", "GET|returnType|0||kotlin.reflect.KType", (32, 25), (64, 16)),
            ("KCallable", "GET|typeParameters|0||kotlin.collections.List", (35, 44)),
        ],
    ),
    "internal-paths": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (26, 74), (32, 17), (36, 39), (39, 57), (42, 64), (45, 61)),
        (FULL_CLASS, "GET|declaredMemberFunctions|0||kotlin.collections.Collection", (42, 31)),
    ], [
        ("KClass", "GET|members|0||kotlin.collections.Collection", (23, 18), (41, 67)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (27, 25)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (27, 50), (27, 80), (32, 81), (45, 89)),
        ("KCallable", "GET|visibility|0||kotlin.reflect.KVisibility", (28, 11), (32, 37)),
        (FULL_CLASS, "GET|memberFunctions|0||kotlin.collections.Collection", (35, 66), (38, 44), (46, 26), (47, 38)),
        (FULL_CLASS, "GET|memberProperties|1||kotlin.collections.Collection", (43, 68), (44, 34), (45, 32)),
    ]),
    "erased-gauges": source_contract([
        ("KCallable", "GET|name|0||kotlin.String", (32, 38), (33, 37), (75, 51)),
        ("KParameter", "GET|type|0||kotlin.reflect.KType", (37, 64)),
        ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (37, 69)),
        ("KParameter", "GET|isOptional|0||kotlin.Boolean", (43, 38)),
        ("KParameter", "GET|isVararg|0||kotlin.Boolean", (82, 20)),
    ], [
        ("KClass", "GET|members|0||kotlin.collections.Collection", (31, 24), (75, 31)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (34, 23), (36, 24), (76, 35)),
        ("KMutableProperty", "GET|setter|0||kotlin.reflect.KMutableProperty.Setter", (35, 24)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (38, 24), (41, 29), (81, 20)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*",
         (39, 24), (40, 12), (42, 26), (78, 13), (78, 54), (80, 24)),
    ]),
    "text-relays": source_contract([
        ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (12, 27)),
        ("KType", "GET|arguments|0||kotlin.collections.List", (17, 21)),
        ("KTypeProjection", "GET|type|0||kotlin.reflect.KType", (17, 47)),
        ("KType", "GET|isMarkedNullable|0||kotlin.Boolean", (18, 29)),
        ("KCallable", "GET|name|0||kotlin.String", (22, 60)),
        ("KParameter", "GET|type|0||kotlin.reflect.KType", (25, 40)),
    ], [
        ("KClass", "GET|members|0||kotlin.collections.Collection", (22, 35)),
        ("KCallable", "GET|parameters|0||kotlin.collections.List", (25, 22), (28, 35)),
        ("KCallable", "GET|returnType|0||kotlin.reflect.KType", (25, 67)),
        ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (29, 27)),
        ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (31, 49)),
    ]),
    "kotlin-relays": source_contract(
        [
            ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (15, 38)),
            ("KClass", "GET|simpleName|0||kotlin.String", (16, 30)),
            ("KTypeParameter", "GET|name|0||kotlin.String", (17, 35)),
            ("KType", "GET|arguments|0||kotlin.collections.List", (20, 23)),
            ("KTypeProjection", "GET|type|0||kotlin.reflect.KType", (20, 49)),
            ("KType", "GET|isMarkedNullable|0||kotlin.Boolean", (21, 38)),
            ("KCallable", "GET|name|0||kotlin.String", (25, 60)),
            ("KParameter", "GET|type|0||kotlin.reflect.KType", (28, 46)),
        ],
        [
            ("KClass", "GET|members|0||kotlin.collections.Collection", (25, 35)),
            ("KCallable", "GET|parameters|0||kotlin.collections.List", (28, 28), (33, 36)),
            ("KCallable", "GET|returnType|0||kotlin.reflect.KType", (29, 29)),
            ("KCallable", "FUNCTION|callBy|0|kotlin.collections.Map|*", (34, 26)),
            ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (35, 47)),
        ],
    ),
    "raw-types": source_contract(
        [
            ("KType", "GET|classifier|0||kotlin.reflect.KClassifier", (12, 38)),
            ("KClass", "GET|simpleName|0||kotlin.String", (13, 30)),
            ("KTypeParameter", "GET|name|0||kotlin.String", (14, 35)),
            ("KType", "GET|isMarkedNullable|0||kotlin.Boolean", (17, 25)),
            ("KType", "GET|arguments|0||kotlin.collections.List", (18, 25), (18, 59)),
            ("KTypeProjection", "GET|variance|0||kotlin.reflect.KVariance", (19, 35)),
            ("KTypeProjection", "GET|type|0||kotlin.reflect.KType", (20, 32)),
            ("KCallable", "GET|name|0||kotlin.String", (26, 60)),
            ("KParameter", "GET|type|0||kotlin.reflect.KType", (29, 44)),
        ],
        [
            ("KClass", "GET|members|0||kotlin.collections.Collection", (26, 35)),
            ("KCallable", "GET|parameters|0||kotlin.collections.List", (29, 26)),
            ("KCallable", "GET|returnType|0||kotlin.reflect.KType", (30, 29)),
            ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (34, 51)),
        ],
    ),
    "platform-types": source_contract(
        [
            ("KType", "GET|isMarkedNullable|0||kotlin.Boolean", (12, 25)),
            ("KType", "GET|arguments|0||kotlin.collections.List", (13, 24), (40, 69)),
            ("KTypeProjection", "GET|type|0||kotlin.reflect.KType", (13, 56)),
            ("KTypeProjection", "GET|variance|0||kotlin.reflect.KVariance", (40, 88)),
            ("KCallable", "GET|name|0||kotlin.String", (17, 60), (32, 56)),
            ("KTypeParameter", "GET|upperBounds|0||kotlin.collections.List", (19, 47)),
            ("KParameter", "GET|type|0||kotlin.reflect.KType", (22, 66), (40, 64)),
        ],
        [
            ("KClass", "GET|members|0||kotlin.collections.Collection", (17, 35), (32, 31)),
            ("KCallable", "GET|typeParameters|0||kotlin.collections.List", (19, 23)),
            ("KCallable", "GET|parameters|0||kotlin.collections.List", (22, 25), (40, 46)),
            ("KCallable", "GET|returnType|0||kotlin.reflect.KType", (23, 27)),
            ("KCallable", "FUNCTION|call|0|kotlin.Array...|*", (35, 31), (36, 30), (39, 49)),
        ],
    ),
    "projection-views": source_contract(
        [
            ("KType", "GET|arguments|0||kotlin.collections.List", (17, 48)),
            ("KTypeProjection", "GET|variance|0||kotlin.reflect.KVariance", (18, 27)),
            ("KTypeProjection", "GET|type|0||kotlin.reflect.KType", (24, 18)),
            ("KCallable", "GET|name|0||kotlin.String", (28, 50)),
            ("KTypeParameter", "GET|upperBounds|0||kotlin.collections.List", (31, 67)),
            ("KParameter", "GET|type|0||kotlin.reflect.KType", (34, 46)),
        ],
        [
            ("KClass", "GET|members|0||kotlin.collections.Collection", (28, 25)),
            ("KCallable", "GET|typeParameters|0||kotlin.collections.List", (31, 43)),
            ("KCallable", "GET|parameters|0||kotlin.collections.List", (34, 28)),
            ("KCallable", "GET|returnType|0||kotlin.reflect.KType", (35, 29)),
        ],
    ),
    "method-owners": method_contract(
        [
            ("KType", "classifier", "kotlin.reflect.KClassifier", (15, 34)),
            ("KClass", "simpleName", "kotlin.String", (15, 59), (40, 8)),
            ("KCallable", "name", "kotlin.String", (18, 72), (18, 95), (19, 24), (20, 80), (25, 51), (60, 44)),
            ("KParameter", "type", "kotlin.reflect.KType", (19, 52), (26, 86)),
            ("KParameter", "name", "kotlin.String", (26, 54)),
            ("KParameter", "kind", "kotlin.reflect.KParameter.Kind", (26, 70)),
            ("KParameter", "annotations", "kotlin.collections.List", (31, 42), (35, 40)),
        ],
        [
            ("KCallable", "parameters", "kotlin.collections.List", (19, 34), (21, 38), (22, 42)),
            ("KMutableProperty", "setter", "kotlin.reflect.KMutableProperty.Setter", (22, 35), (23, 64), (34, 39)),
            ("KProperty", "getter", "kotlin.reflect.KProperty.Getter", (23, 37), (33, 39), (62, 60)),
            ("KCallable", "returnType", "kotlin.reflect.KType", (25, 67)),
            ("KCallable", "isAbstract", "kotlin.Boolean", (28, 21)),
            ("KCallable", "isOpen", "kotlin.Boolean", (28, 56)),
            ("KCallable", "isFinal", "kotlin.Boolean", (28, 87)),
            ("KCallable", "annotations", "kotlin.collections.List",
             (30, 40), (32, 39), (33, 46), (34, 46), (62, 27), (62, 67)),
            ("KClass", "members", "kotlin.collections.Collection", (40, 34), (58, 24), (73, 17)),
        ],
    ),
    "method-parameters": method_contract(
        [
            ("KParameter", "annotations", "kotlin.collections.List", (31, 23)),
            ("KParameter", "name", "kotlin.String", (32, 24)),
            ("KParameter", "index", "kotlin.Int", (32, 35)),
            ("KParameter", "kind", "kotlin.reflect.KParameter.Kind", (32, 47)),
            ("KParameter", "type", "kotlin.reflect.KType", (32, 59)),
            ("KType", "classifier", "kotlin.reflect.KClassifier", (32, 64)),
            ("KClass", "simpleName", "kotlin.String", (32, 89)),
            ("KCallable", "name", "kotlin.String", (38, 41), (39, 34), (39, 57)),
        ],
        [
            ("KCallable", "parameters", "kotlin.collections.List", (30, 19)),
            ("KClass", "members", "kotlin.collections.Collection", (36, 47)),
            ("KMutableProperty", "setter", "kotlin.reflect.KMutableProperty.Setter", (38, 64)),
            ("KCallable", "annotations", "kotlin.collections.List", (50, 21)),
            ("KCallable", "isOpen", "kotlin.Boolean", (51, 34)),
        ],
    ),
}


def wire(log):
    # All four public messages and the final total must survive before a missing trace is evidence.
    expected = "calls=4 constants=0 direct=0 standard=0 indexed=0 fallback=0 unsupported=4 supportedCoverage=0.0%"
    summaries = [line for line in log.splitlines() if "compilation report:" in line]
    if summaries != ["i: Reflekt compilation report: " + expected]:
        raise ValueError("Missing or unexpected diagnostic summary")
    messages = diagnostics(log, "REPORT")
    if [(op, reason) for _, _, _, op, reason in messages] != [
            (unquote(name), "unsupported operation requires JVM reflection") for name in WIRE]:
        raise ValueError("Incomplete unsupported-operation diagnostics")
    owner = "kotlinx.reflect.lite.foreign.Foreign"
    decisions = [line for line in log.splitlines() if "Reflekt decision " in line]
    if not decisions:
        return []
    names = []
    for ordinal, (line, message) in enumerate(zip(decisions, messages, strict=True), 1):
        path, row, col, _, _ = message
        prefix = f"i: {path}:{row}:{col} Reflekt decision {ordinal} LITE|{owner}|{owner}|FUNCTION|"
        suffix = "|0||kotlin.Int|false Unsupported risk=true"
        if not (line.startswith(prefix) and line.endswith(suffix)):
            raise ValueError("Unexpected trace operation or location")
        names.append(line[len(prefix):-len(suffix)])
    return names


def repeated_handle_lookup(rows):
    # A fused members.single predicate can be counted once by the fusion pass
    # and again by traversal. Require both exact calls and every other source site.
    sites = {(33, 31), (33, 51)}
    expected = Counter(SOURCE_CONTRACTS["handles"][0].keys()) + Counter(sites)
    actual = Counter((row.line, row.column) for row in rows)
    copies = Counter(row for row in rows if (row.line, row.column) in sites)
    return actual == expected and all(count == 2 and not row.risk for row, count in copies.items())


def report_unit(profile):
    # A library upgrade follows the already compiled caller.
    return units(profile)[0 if profile in REPLACEMENTS else -1]


def report_source(profile):
    # The binary-arguments launcher prints the result of a query shared with incremental tests.
    if profile == "binary-arguments":
        return ADDITIONAL_SOURCES[profile]
    return FIXTURES / (report_unit(profile) + ".kt")


def source_decisions(log, profile):
    path = report_source(profile)
    source = path.read_text().splitlines()
    origins = {path.name, path.relative_to(ROOT).as_posix(), path.as_posix()}
    rows = read_trace(log)
    seen = set()
    for row in rows:
        if row.source.replace("\\", "/") not in origins or not 1 <= row.line <= len(source) or row.column < 2:
            raise ValueError("Unexpected decision source or position")
        line = source[row.line - 1]
        # Unlike member calls, imported typeOf literals have no leading dot.
        site = row.line, row.column
        bare = profile in SOURCE_CONTRACTS and SOURCE_CONTRACTS[profile][0].get(site) == TYPE_OF
        token = re.match(r"[ (](typeOf)<" if bare else r"\.(\w+)", line[row.column - 2:])
        if line.lstrip().startswith("import ") or not token or token[1] != row.operation.split("|")[4]:
            raise ValueError("Decision must point at the named call")
        seen.add(site)
    if len(seen) != len(rows) and not (profile == "handles" and repeated_handle_lookup(rows)):
        raise ValueError("Duplicate decision for a single call")
    return rows


def binding_signature(name):
    if name == "name":
        return "KOTLIN|kotlin.reflect.KCallable|kotlin.reflect.KCallable|GET|name|0||kotlin.String|false"
    arity = 1 if name.endswith("Properties") else 0
    return f"KOTLIN|kotlin.reflect.full|kotlin.reflect.KClass|GET|{name}|{arity}||kotlin.collections.Collection|false"


def class_signature(name):
    if name == "classifier":
        return "KOTLIN|kotlin.reflect.KType|kotlin.reflect.KType|GET|classifier|0||kotlin.reflect.KClassifier|false"
    extensions = {
        "allSupertypes": "GET|allSupertypes|0||kotlin.collections.Collection",
        "allSuperclasses": "GET|allSuperclasses|0||kotlin.collections.Collection",
        "companionObject": "GET|companionObject|0||kotlin.reflect.KClass",
        "companionObjectInstance": "GET|companionObjectInstance|0||kotlin.Any",
        "createInstance": "FUNCTION|createInstance|1||*",
        "primaryConstructor": "GET|primaryConstructor|1||kotlin.reflect.KFunction",
        "starProjectedType": "GET|starProjectedType|0||kotlin.reflect.KType",
    }
    if name in extensions:
        owner = "KClassifier" if name == "starProjectedType" else "KClass"
        return f"KOTLIN|kotlin.reflect.full|kotlin.reflect.{owner}|{extensions[name]}|false"
    result = {
        "simpleName": "kotlin.String", "isFinal": "kotlin.Boolean", "visibility": "kotlin.reflect.KVisibility", "objectInstance": "*",
        "annotations": "kotlin.collections.List", "typeParameters": "kotlin.collections.List",
        "supertypes": "kotlin.collections.List", "nestedClasses": "kotlin.collections.Collection",
        "constructors": "kotlin.collections.Collection", "members": "kotlin.collections.Collection",
    }.get(name)
    return f"KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|{name}|0||{result}|false"


def source_signature(owner, signature):
    if isinstance(owner, str):
        owner = ("KOTLIN", f"kotlin.reflect.{owner}", f"kotlin.reflect.{owner}")
    # Only suspend extensions supply an explicit final flag in the pinned shapes.
    return "|".join((*owner, signature if signature.endswith("|true") else signature + "|false"))


def checked_signature(profile, row):
    name = row.operation.split("|")[4]
    if profile == "reified":
        if name == "simpleName":
            return class_signature(name)
        if name == "isReified":
            return source_signature("KTypeParameter", "GET|isReified|0||kotlin.Boolean")
        if name in {"typeParameters", "parameters"}:
            return source_signature("KCallable", f"GET|{name}|0||kotlin.collections.List")
        if name == "call":
            return source_signature("KCallable", "FUNCTION|call|0|kotlin.Array...|*")
        return binding_signature(name)
    if profile == "compatibility" and name == "typeOf":
        return source_signature(*TYPE_OF)
    if profile == "local-rows" and name == "annotations":
        return class_signature(name)
    if (profile in {"bindings", "stored", "parent-rows", "local-rows", "derivations"}
            and name not in {"constructors", "members", "typeParameters"}):
        return binding_signature(name)
    if profile == "dsl-owners":
        if name == "classOf":
            return "DSL|io.heapy.reflekt.Reflekt|io.heapy.reflekt.Reflekt|FUNCTION|classOf|1||kotlin.reflect.KClass|false"
        # This is the DSL factory. The three other createInstance calls use kotlin.reflect.full.
        if (row.line, row.column) == (31, 70):
            return "DSL|io.heapy.reflekt.Reflekt|io.heapy.reflekt.Reflekt|FUNCTION|createInstance|1||*|false"
    return class_signature(name)


CHECKED_PROFILES = {
    "bindings", "reified", "parent-rows", "local-rows", "class-queries", "dsl-owners", "stored", "parent-shapes",
    "columns", "compatibility", "derivations", "jvm-factories", "foreign-defaults", "creation-full", "rejections",
}


def risks(log, profile):
    rows = source_decisions(log, profile)
    if profile == "outer-local":
        actual = {(row.line, row.column): row.operation for row in rows}
        if actual != {site: f"KOTLIN|kotlin.reflect.{owner}|kotlin.reflect.{owner}|{signature}|false"
                      for site, (owner, signature) in INNER_SITES.items()}:
            raise ValueError("Unexpected inner-class operation or signature")
    expected = Counter([*WARNINGS[profile], *SAFE_SITES.get(profile, ())])
    if profile in CHECKED_PROFILES and (len(rows) != expected.total() or any(
            row.operation != checked_signature(profile, row) for row in rows)):
        raise ValueError("Unexpected source call or signature")
    repeated = {label.split()[1] for label in expected if " " in label}

    def label(line, column, operation):
        return f"{line}:{column} {operation}" if operation in repeated else operation

    # A missing warning is evidence only if the corresponding operation was still analyzed.
    if expected - Counter(label(row.line, row.column, row.operation.split("|")[4]) for row in rows):
        raise ValueError("Missing decision for a checked fallback site")
    if any(row.risk and row.route != "Indexed" for row in rows):
        raise ValueError("Only indexed decisions may report possible JVM fallback")
    messages = diagnostics(log, "REPORT") if "Reflekt REPORT:" in log else []
    sites = Counter((d.source, d.line, d.column, d.operation.split("|")[4]) for d in rows if d.risk)
    if sites != Counter(m[:4] for m in messages) or any(
            m[4] != "indexed operation may require JVM fallback" for m in messages):
        raise ValueError("Fallback warnings and named source decisions disagree")
    return sorted(label(m[1], m[2], m[3]) for m in messages)


def unsupported_warnings(log, profile="enums"):
    rows = source_decisions(log, profile)
    messages = diagnostics(log, "REPORT") if "Reflekt REPORT:" in log else []
    sites = set()
    anchors = 0
    for row in rows:
        api, owner, _, _, name, *_ = row.operation.split("|")
        if (api == "KOTLIN" and owner == "kotlin.reflect.KClass" and name == "isFinal"
                and not row.risk and row.route == "Constant"):
            anchors += 1
            continue
        if profile == "dispatch":
            signature = DISPATCH.get((row.line, row.column))
            expected = signature is not None and row.operation == "|".join((
                "LITE", signature[0], ACTION, "FUNCTION", signature[1], "0", *signature[2:], "false",
            ))
        elif profile == "foreign":
            expected = api == "LITE" and owner == "kotlinx.reflect.lite.foreign.Shade" and name == "pigment"
        else:
            expected = (api == "KOTLIN" and owner in {
                "kotlin.reflect.KVisibility", "kotlin.reflect.KVariance", "kotlin.reflect.KParameter.Kind",
            } and name in {"ordinal", "name", "entries", "values", "valueOf", "compareTo"})
        if not expected or not row.risk or row.route != "Unsupported":
            raise ValueError("Unexpected unsupported decision")
        sites.add((row.source, row.line, row.column, name, "unsupported operation requires JVM reflection"))
    if anchors != 1 or len(rows) != len(sites) + 1 or Counter(messages) != Counter(sites):
        raise ValueError("Unsupported diagnostic and decision sites disagree")
    if profile == "foreign":
        return sorted(m[3] for m in messages)
    return sorted(f"{row}:{col} {name}" for _, row, col, name, _ in messages)


def link_sites():
    # The fixture contains one fused predicate. Check the user-written operations independently of the trace.
    calls = set("constructor classOf objectInstance allSuperclasses allSupertypes simpleName classifier "
                "arguments type memberProperties members name safeCast isInstance".split())
    source = (FIXTURES / "Links.kt").read_text().splitlines()
    return {(line, match.start(1) + 1, match[1]) for line, text in enumerate(source, 1)
            if not text.startswith("import ") for match in re.finditer(r"\.(\w+)", text) if match[1] in calls}


def link_call_count(log):
    # read_trace requires a complete, arithmetically consistent public report before any count is observable.
    rows = source_decisions(log, "links")
    actual = {(row.line, row.column, row.operation.split("|")[4]) for row in rows}
    expected = link_sites()
    consumed = (33, 55, "name")
    if consumed not in expected or actual not in (expected, expected - {consumed}):
        raise ValueError("A call outside the fused predicate changed")
    for row in rows:
        if row.operation.split("|")[4] == "name" and (
                row.operation != "KOTLIN|kotlin.reflect.KCallable|kotlin.reflect.KCallable|GET|name|0||kotlin.String|false"
                or row.route != "Standard" or row.risk):
            raise ValueError("Unexpected callable name operation")
    return len(rows)


def compound_warnings(log):
    # Consuming ++uses requires a second getter. A discarded uses++ requires only the read and write.
    operations = {(12, 5): ["get", "set"], (13, 19): ["get", "set", "get #2"]}
    lookup = ("java.lang.Class", "getDeclaredMethod")
    invoke = ("java.lang.reflect.Method", "invoke")
    methods = {(16, 29): lookup, (18, 24): invoke, (20, 16): invoke,
               (23, 17): ("java.lang.reflect.InvocationTargetException", "getTargetException")}
    counts = Counter()
    sites, labels = [], []
    anchor = 0
    for row in read_trace(log):
        site = (row.line, row.column)
        api, owner, _, form, name, *_ = row.operation.split("|")
        if row.file != "Compound.kt":
            raise ValueError("Unexpected compound source")
        if site == (15, 29) and name == "isFinal" and row.route == "Constant" and not row.risk:
            anchor += 1
            continue
        if not row.risk or row.route != "Unsupported":
            raise ValueError("Unexpected compound decision")
        label = ""
        if site in operations and api == "LITE" and owner == LITE + ".foreign" and name == "uses":
            if counts[site] >= len(operations[site]):
                raise ValueError("Repeated compound operation")
            label = operations[site][counts[site]]
            if form != label.split()[0].upper():
                raise ValueError("Wrong compound accessor")
        elif api != "JAVA" or form != "FUNCTION" or methods.get(site) != (owner, name) or counts[site]:
            raise ValueError("Wrong JVM call")
        counts[site] += 1
        reason = "unsupported operation requires JVM reflection" + (", " + label if label else "")
        sites.append((row.source, *site, name, reason))
        labels.append(f"{row.line}:{row.column} {name}" + (" " + label if label else ""))
    messages = diagnostics(log, "REPORT") if "Reflekt REPORT:" in log else []
    if (anchor != 1 or Counter(messages) != Counter(sites) or
            any(counts[s] not in (0, len(forms)) for s, forms in operations.items())):
        raise ValueError("Missing or repeated compound diagnostic")
    return sorted(labels)


def selector_sites():
    # Match the expressions only. The output string also contains the literal text "selector.name".
    source = (FIXTURES / "Selectors.kt").read_text().splitlines()
    calls = re.compile(r"(?:\b(?:it|type|pick|other)|})\.(members|name|call)\b")
    return Counter((line, match.start(1) + 1, match[1]) for line, text in enumerate(source, 1)
                   for match in calls.finditer(text))


def selector_call_count(log):
    expected = selector_sites()
    member, name = (19, 22, "members"), (19, 42, "name")
    shapes = {
        "members": ("KClass", "GET|members|0||kotlin.collections.Collection"),
        "name": ("KCallable", "GET|name|0||kotlin.String"),
        "call": ("KCallable", "FUNCTION|call|0|kotlin.Array...|*"),
    }
    actual = Counter()
    for row in read_trace(log):
        op = row.operation.split("|")[4]
        if op not in shapes or row.file != "Selectors.kt":
            raise ValueError("Unexpected selector operation")
        owner, shape = shapes[op]
        if row.operation != f"KOTLIN|kotlin.reflect.{owner}|kotlin.reflect.{owner}|{shape}|false":
            raise ValueError("Wrong selector signature")
        actual[row.line, row.column, op] += 1
    if member not in expected or name not in expected or actual not in (
            expected, expected - Counter([name]), expected + Counter([member, name])):
        raise ValueError("A call outside the fused selector changed")
    if actual[member] == 2:
        labels = sorted(reason for _, line, col, op, reason in diagnostics(log, "REPORT")
                        if (line, col, op) == member)
        if labels != ["indexed operation may require JVM fallback, get" + suffix for suffix in ("", " #2")]:
            raise ValueError("A double-counted lookup requires both public warnings")
    return actual.total()


def source_reasons(row):
    if row.route == "Indexed":
        return {INDEXED_REASON}
    if row.route == "Unsupported":
        return {UNSUPPORTED_REASON}
    if row.route != "Fallback":
        raise ValueError("A risk needs a fallback or unsupported operation")
    api, _, receiver, *_ = row.operation.split("|")
    reasons = {"reflection rewriting is disabled"} if api != "DSL" else set()
    if api == "LITE":
        reasons.add("Lite adapter is absent. Enable reflekt { lite.set(true) }")
    if api == "KOTLIN" and receiver in {"kotlin.reflect.KClass", "kotlin.reflect.KClassifier"}:
        reasons.add(CLASS_RECEIVER_REASON)
    return reasons


def source_report(log, profile):
    signatures, expected = SOURCE_CONTRACTS[profile]
    if log is None:
        return {"REPORT.calls": len(signatures), "REPORT.fallback": expected}
    rows = source_decisions(log, profile)
    if profile == "dispatch-views" and {(r.line, r.column) for r in rows} != signatures.keys():
        raise ValueError("Incomplete callable view comparison")
    extensions = APPLICATION_EXTENSIONS.get(profile)
    if extensions:
        if not signatures.keys() <= {(r.line, r.column) for r in rows}:
            raise ValueError("Incomplete library call comparison")
        signatures = signatures | extensions
    risks = {}
    for row in rows:
        site = row.line, row.column
        if site in BUSINESS_CALLS.get(profile, {}):
            api, _, actual = row.operation.partition("|")
            if api not in {"KOTLIN", "LITE", "JAVA"} or actual != BUSINESS_CALLS[profile][site] or row.route != "Unsupported":
                raise ValueError("Unexpected business call or signature")
        else:
            owner, signature = signatures.get(site, (None, None))
            owners = owner if isinstance(owner, frozenset) else (owner,)
            if not owner or not any(row.operation == source_signature(o, signature) for o in owners):
                raise ValueError("Unexpected source call or signature")
        if row.route == "Invalid" or (row.route in {"Unsupported", "Fallback"} and not row.risk):
            raise ValueError("Invalid source decision")
        if row.risk:
            risks[row.source, row.line, row.column, row.operation.split("|")[4]] = source_reasons(row)
    warnings = []
    for path, line, col, name, reason in diagnostics(log, "REPORT") if "Reflekt REPORT:" in log else ():
        if reason not in risks.pop((path, line, col, name), ()):
            raise ValueError("Unexpected source warning")
        warnings.append(f"{line}:{col} {name} ({reason})")
    if risks:
        raise ValueError("Missing source warning")
    return {"REPORT.calls": len(rows), "REPORT.fallback": sorted(warnings)}


def check_report(log):
    """A public summary and every warning must agree with the recorded calls, even on value-only fixtures."""
    rows = read_trace(log)
    messages = diagnostics(log, "REPORT") if "Reflekt REPORT:" in log else []
    risks = Counter((d.source, d.line, d.column, unquote(d.operation.split("|")[4])) for d in rows if d.risk)
    if risks != Counter(message[:4] for message in messages):
        raise ValueError("Public REPORT warnings do not match the recorded operations")
    return rows, messages


_FUNCTIONS = (FULL_CLASS, "GET|memberFunctions|0||kotlin.collections.Collection")
_NAME = ("KCallable", "GET|name|0||kotlin.String")
HISTORY_SITES = {
    ("Canary.kt", 11, 46): _FUNCTIONS,
    ("Query.kt", 8, 38): _FUNCTIONS,
    ("Query.kt", 9, 38): _FUNCTIONS,
    ("Query.kt", 10, 44): _NAME,
    ("Query.kt", 10, 65): ("KCallable", "FUNCTION|call|0|kotlin.Array...|*"),
    ("Query.kt", 11, 41): _NAME,
    ("Query.kt", 11, 75): _NAME,
}


RETENTION_SITES = {
    ("Canary.kt", 8, 47): ("KClass", "GET|annotations|0||kotlin.collections.List"),
    ("Query.kt", 5, 51): ("KClass", "GET|annotations|0||kotlin.collections.List"),
}


HEADER_SITES = {
    ("Canary.kt", 8, 47): RETENTION_SITES["Canary.kt", 8, 47],
    ("Query.kt", 8, 33): (FULL_CLASS, "GET|companionObject|0||kotlin.reflect.KClass"),
    ("Query.kt", 9, 41): ("KClass", "GET|simpleName|0||kotlin.String"),
}


def history_report(logs, profile):
    """Keep warnings separate across initial compilation, edit, query refresh and clean rebuild."""
    # Older launchers export only the histories present in their own campaign.
    if profile == history.NAME:
        sites = HISTORY_SITES
    elif profile == history.RETENTION:
        sites = RETENTION_SITES
    elif profile == history.HEADER:
        sites = HEADER_SITES
    else:
        raise ValueError(f"Unknown history {profile}")
    rounds = ("History", "HistoryEdit", "HistoryRefresh", "HistoryClean")
    if logs is None:
        return {"REPORT.fallback": sorted(
            f"{phase}/{file}:{line}:{column} {sig[1].split('|')[1]} ({INDEXED_REASON})"
            for phase in rounds if phase != "HistoryEdit"
            for (file, line, column), sig in sites.items() if profile == history.NAME and sig != _NAME
        )}
    if set(logs) != set(rounds):
        raise ValueError("Incomplete history reports")
    warnings = []
    root = None
    for phase in rounds:
        rows, messages = check_report(normalize(logs[phase]))
        seen, reasons = set(), {}
        for row in rows:
            directory, _, file = row.source.replace("\\", "/").rpartition("/")
            if root is None:
                root = directory
            site = file, row.line, row.column
            if (directory != root or not directory.endswith("/src") or phase == "HistoryEdit" or site in seen
                    or site not in sites or row.operation != source_signature(*sites[site])
                    or row.route == "Invalid" or (row.route in {"Unsupported", "Fallback"} and not row.risk)):
                raise ValueError("Unexpected history source decision")
            seen.add(site)
            if row.risk:
                reasons[site] = source_reasons(row)
        for source, line, column, name, reason in messages:
            file = source.replace("\\", "/").rsplit("/", 1)[-1]
            if reason not in reasons[file, line, column]:
                raise ValueError("Unexpected history source warning")
            warnings.append(f"{phase}/{file}:{line}:{column} {name} ({reason})")
    return {"REPORT.fallback": sorted(warnings)}


def emitted(name, logs, version):
    """Use the same reporting mode when recording a run and when reviewing its raw logs."""
    if name in PORTABLE_REPORTS:
        return observations(name, logs[units(name)[-1]], version=version)
    if name in PORTABLE_PROFILES or name == "js":
        return {}
    if name in history.NAMES:
        return history_report(logs, name)
    caller = report_unit(name)
    reports = {unit: normalize(logs[unit]) for unit in units(name)}
    for unit, output in reports.items():
        rows, _ = check_report(output)
        if name in REPLACEMENTS and unit != caller and rows:
            raise ValueError("Unexpected reflection in the replacement library")
    return observations(name, reports[caller])


def portable_with_hidden(messages, *, raw=False):
    # A missing producer reader falls back to a name lookup in both the stored and fused catalogs.
    def lookup(site):
        if raw:
            site = f"integration/compiler_oracles/PortableReader.kt:{site}: info: reflekt REPORT:"
        return f"{site} catalogOf (domain.Published requires loading inaccessible JVM type domain.HiddenSignal by name)"

    return [lookup("37:18"), *messages, lookup("44:10")]


def portable_lines(log, version):
    lines = [line for line in log.splitlines() if not line.startswith("Picked up JAVA_TOOL_OPTIONS:")
             and not MARKER.fullmatch(line)]
    if (version not in VERSIONS or not lines or not log.endswith("\n")
            or not re.fullmatch(rf"info: kotlinc-jvm {re.escape(version)} \(JRE 17(?:[.+-][^()]+)?\)", lines[0])):
        raise ValueError("Missing portable reader K2/JDK 17 INFO")
    return lines[1:]


def filter_lookups():
    # Each query kind must supply both independent source sites. No singleton warnings.
    def lookup(site, root):
        return f"{site} catalogOf (java.util.Optional{root} requires loading inaccessible JVM type jdk.internal.ValueBased by name)"

    subtypes = [lookup("36:16", "Long"), lookup("38:17", "Double")]
    annotations = [lookup("40:17", "Int"), lookup("42:16", "")]
    return subtypes, annotations, subtypes + annotations


def ancestor_lookups():
    # These siblings share both a package-private superclass and an exported interface.
    def lookup(site, root, parent):
        return (f"{site} catalogOf (java.util.concurrent.atomic.{root} requires loading "
                f"inaccessible JVM type {parent} by name)")

    return tuple([lookup("20:17", "LongAdder", parent), lookup("21:16", "DoubleAdder", parent)]
                 for parent in ("java.util.concurrent.atomic.Striped64", "java.io.Serializable"))


def paired_report(log, version, reader, sites, alternatives):
    if log is None:
        return []
    prefix = f"integration/compiler_oracles/{reader}.kt:"

    def warning(site):
        return (f"{prefix}{site}: warning: reflekt REPORT: catalogOf omits unavailable SOURCE annotation "
                "publish.CompileOnlyMarker on domain.CompanionEntry. Add the marker to the consumer classpath to include it.")

    lines = portable_lines(log, version)
    for lookups in ([], *alternatives):
        infos = [prefix + row.replace(" ", ": info: reflekt REPORT: ", 1) for row in lookups]
        if lines == [warning(sites[0]), *infos, warning(sites[1])]:
            return lookups
    raise ValueError("Incomplete portable filter diagnostics" if reader == "StockReader"
                     else "Incomplete portable parent diagnostics")


def filter_report(log, version):
    return paired_report(log, version, "StockReader", ("35:17", "44:16"), filter_lookups())


def ancestor_report(log, version):
    return paired_report(log, version, "AdderReader", ("20:17", "21:16"), ancestor_lookups())


def portable_report(log, version):
    # Both live queries need an unavailable SOURCE marker and a concealed JDK annotation.
    # An absent lookup is evidence only with both independent warnings and a live INFO channel.
    complete, warnings, lookups = [], [], []
    for location, root in (("37:18", "Optional"), ("39:74", "OptionalLong")):
        where = f"integration/compiler_oracles/PortableReader.kt:{location}:"
        warning = (f"{where} warning: reflekt REPORT: catalogOf omits unavailable SOURCE annotation "
                   "publish.CompileOnlyMarker on domain.CompanionEntry. Add the marker to the consumer classpath to include it.")
        lookup = f"catalogOf (java.util.{root} requires loading inaccessible JVM type jdk.internal.ValueBased by name)"
        warnings.append(warning)
        info = f"{where} info: reflekt REPORT: {lookup}"
        # The fused query visits OptionalLong first. Its trailing warning also detects truncated output.
        complete.extend((warning, info) if root == "Optional" else (info, warning))
        lookups.append(f"{location} {lookup}")
    if log is None:
        return lookups
    lines = portable_lines(log, version)
    if lines == warnings:
        return []
    if lines == portable_with_hidden(complete, raw=True):
        return portable_with_hidden(lookups)
    if lines != complete:
        raise ValueError("Missing, unexpected or misplaced portable REPORT messages")
    return lookups


PORTABLE_REPORTS = {
    "portable-binary": portable_report, "portable-filter": filter_report, "portable-parents": ancestor_report,
}


def complete_lookups(profile, before):
    if profile == "portable-parents":
        return ancestor_lookups()
    if profile == "portable-filter":
        return filter_lookups()
    return [], portable_with_hidden(before)


def observations(name, log=None, *, version=None):
    """With no log, return the fixture contract. Every supplied log must pass independent checks."""
    values = {}
    if name in history.NAMES:
        return history_report(log, name)
    if name in PORTABLE_REPORTS:
        return {"REPORT.portable": PORTABLE_REPORTS[name](log, version)}
    if name in SOURCE_CONTRACTS:
        return source_report(log, name)
    if name in UNSUPPORTED:
        key, expected = UNSUPPORTED[name]
        values[key] = expected if log is None else unsupported_warnings(log, name)
    if name in WARNINGS:
        values["REPORT.fallback"] = WARNINGS[name] if log is None else risks(log, name)
    if name == "selectors":
        values["REPORT.calls"] = selector_sites().total() if log is None else selector_call_count(log)
    if name == "links":
        values["REPORT.calls"] = len(link_sites()) if log is None else link_call_count(log)
    if name == "compound":
        values["REPORT.compound"] = COMPOUND if log is None else compound_warnings(log)
    if name == "diagnostics":
        values["REPORT.encodedNames"] = WIRE if log is None else wire(log)
    return values
