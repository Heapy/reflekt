"""Fixed, human-readable contracts independent of the tested compiler helpers."""
from pathlib import Path
from urllib.parse import quote

from compiler_mutation.plan import VERSIONS

# Group each public class query by the semantic result it asks for.
METADATA = """annotations typeParameters starProjectedType supertypes allSupertypes superclasses
               allSuperclasses nestedClasses sealedSubclasses companionObject""".split()
DISCOVERY = """constructors primaryConstructor companionObjectInstance members declaredMembers functions
                declaredFunctions memberProperties declaredMemberProperties memberFunctions declaredMemberFunctions
                memberExtensionProperties declaredMemberExtensionProperties memberExtensionFunctions
                declaredMemberExtensionFunctions""".split()
INTRINSICS = """staticFunctions staticProperties isData isInner isValue isCompanion isOpen isFinal isSealed isAbstract
                isFun visibility objectInstance createInstance""".split()


def emission():
    fields = {}
    for name in METADATA + DISCOVERY + INTRINSICS:
        key = "".join(("_" if c.isupper() else "") + c.upper() for c in name)
        fields["name." + key] = name
        fields["stored." + key] = name in METADATA
        fields["members." + key] = name in METADATA + DISCOVERY
    return fields


def batch():
    # 40 T-valued declarations with 31 regular T slots each. At most 32 fit
    # a registration. The first rejected row may be read once to price it.
    expected = {"generic.oversized": 1}
    for start, limit, end, visited_to in (
            (0, 1024, 32, 33), (4, 1024, 36, 37), (1, 2, 3, 3),
            (39, 32, 40, 40), (8, 1024, 40, 40)):
        suffix = f".{start}.{limit}"
        expected["typed" + suffix] = end
        expected["generic" + suffix] = end
        expected["visits" + suffix] = str(list(range(start, visited_to)))
    return expected


def keys():
    rows = {}
    for api in ("kotlin.reflect", "kotlinx.reflect.lite"):
        for i in range(45):
            # First owner is KClass. First four names are dispatch exemptions.
            # Form enumeration is GET, SET, FUNCTION.
            rows[f"ordinary.{api}.{i}"] = i in (2, 5, 8, 11)
    for i, name in enumerate(("call", "one two", "one|two", "one%two", "one,two", "λ + x")):
        rows[f"key.{i}"] = (
            f"KOTLIN|kotlin.reflect.full|kotlin.reflect.KCallable|FUNCTION|{quote(name, safe='')}|2|"
            "kotlin.String,p%25%2Cq%7Cr,x%20y|kotlin.Any|true")
    for i, name in ((6, "Δ"), (7, "plus+name")):
        rows[f"key.{i}"] = (
            f"KOTLIN|kotlin.reflect.full|kotlin.reflect.KCallable|FUNCTION|{name}|2|"
            "kotlin.String,p%25%2Cq%7Cr,x%20y|kotlin.Any|true")
    for value in (True, False):
        for flag in ("mayFallback", "functionOnly"):
            rows[f"{flag}.{str(value).lower()}"] = value
    return rows


def compact():
    answers = {}
    for name in ("Plain", "Labeled", "Row", "Generic", "Nested", "LabeledClass", "Sub", "Ancestor"):
        answers["facts." + name] = name in {"Plain", "Labeled", "Row", "Ancestor"}
    for name in ("noArgs", "one", "many", "withDefault", "spread", "delayed", "token", "contextual", "anonymous",
                 "extend", "annotated", "parameterOnly", "deep", "equals", "toString", "hashCode"):
        answers["signature." + name] = name in {
            "noArgs", "one", "withDefault", "spread", "deep", "equals", "toString", "hashCode"}
    for name in ("code", "labeled", "computed", "ref"):
        answers["getter." + name] = name in {"code", "ref"}
    for type_name in ("Plain", "Slots", "DecoratedAny"):
        for method in ("equals", "toString", "hashCode"):
            answers[f"any.{type_name}.{method}"] = (type_name, method) != ("DecoratedAny", "equals")
    return answers


def inline():
    # 1,025 independent annotation values alone exceed the 1,024-row budget.
    return {f"inline.{name}.{separate}": name == "Plain" or name == "ConstructorOnly" and separate == "true"
            for name in ("Plain", "ConstructorOnly", "OnClass", "OnMember") for separate in ("true", "false")}


CLASSES = [("AA" if i < 73 or i == 96 else "A") + f"{i:03d}" for i in range(97)]
FUNCTIONS = [f"f{i:03d}" for i in range(97)]
PROPERTIES = [f"p{i:03d}" for i in range(97)]


def parts():
    # 73 five-character names and 23 four-character names, each with a 213-unit prefix.
    def part(i, size, classes=(), props=(), functions=()):
        return f"{i}:{size}:true:{','.join(classes)}:{','.join(props)}:{','.join(functions)}"

    return {
        "parts.limit": part("null", 21000, CLASSES[:96]),
        "parts.over": part(0, 20782, CLASSES[:95]) + "|" + part(1, 218, CLASSES[96:]),
        "parts.mixed": part("null", 20564, CLASSES[:94], PROPERTIES[:1], FUNCTIONS[:1]),
        "parts.split": "|".join((part(0, 20782, CLASSES[:95]), part(1, 0, props=PROPERTIES[:1]),
                                 part(2, 0, functions=FUNCTIONS[:1]))),
        "parts.all": "|".join((part(0, 21000, CLASSES[:96]), part(1, 218, CLASSES[96:]),
                               part(2, 0, props=PROPERTIES[:96]), part(3, 0, props=PROPERTIES[96:]),
                               part(4, 0, functions=FUNCTIONS[:96]), part(5, 0, functions=FUNCTIONS[96:]))),
    }


def files():
    return {"files.all": "First,Nested:simple,identity:recorded,start,active:false",
            "files.selected": "Kept:exported:allowed:false", "files.none": "none",
            "files.peer": "External:::true", "files.multi": ":combined::false",
            "files.ordinary": ":standalone::true", "files.props": "Settings::enabled:false", "files.accessors": ""}


def weights():
    # A variable includes its initializer. A when subject adds a block, variable and value.
    result = {"payload.constant": 1, "payload.explicit": 3, "payload.omitted": 2, "payload.array": 5,
              "payload.cast": 2, "payload.choice": 5, "payload.subject": 8, "payload.variable": 3,
              "payload.pending": 1}
    # A dispatch receiver and a return token cost two. The setter adds one argument.
    # Four annotated use sites on tagged contribute two tokens each. The projected signature
    # has one receiver, four input tokens and two result tokens including the star.
    cost = {"declared": 6, "parameter": 3, "listed": 5, "project": 7, "readOnly": 2,
            "mutable": 5, "tagged": 13, "nested": 0}
    result.update({"batch." + key: 1 + 1024 - n for key, n in cost.items()})
    return result


def defaults():
    expected = {f"defaults.{kind}.local": "local" for kind in ("Defaults", "Override", "Inherit")}
    expected["defaults.Defaults.two"] = expected["defaults.Defaults.four"] = "local"
    for kind in ("Override", "Inherit"):
        expected[f"defaults.{kind}.two"] = "dispatch.Defaults.two.[1, 2]"
        expected[f"defaults.{kind}.four"] = "inherited.Defaults.four.[1, 2, 3, 4]"
    # The JVM continuation would cross a mask boundary only for exactly 32 value arguments.
    expected.update({"slots.31": "dispatch.Limits.mask31.[31]", "slots.32": "inherited.Limits.mask32.[32]",
                     "slots.33": "dispatch.Limits.mask33.[33]"})
    return expected


def lookup(positive=False):
    expected = {"lookupName": "MEMBERS:target:true:true:false", "lookupReverse": "MEMBERS:other:true:true:false",
                "lookupConstructor": "CONSTRUCTORS:null:true:false:false"}
    if positive:
        return expected
    for suffix in ("Dynamic", "Different", "Bare", "SideEffect", "Foreign", "First", "CtorPredicate", "Type",
                   "NameRead", "Reference", "Array", "List"):
        expected["lookup" + suffix] = "none"
    return expected


def scope(positive=False):
    expected = {}
    for name in ("Plain", "Hidden", "Internal", "Facade", "PrivateFacade", "External"):
        included = name in ("Facade", "Plain", "External")
        unrestricted = "UNINDEXED" if name in ("Hidden", "Internal") else "MODULE" if name == "External" else "FILE"
        expected["local." + name] = True
        expected["included." + name] = included
        expected["origin." + name] = unrestricted
        expected["filtered." + name] = unrestricted if included else "UNINDEXED"
        if not positive or name in ("Facade", "PrivateFacade"):
            expected["companion." + name] = "UNINDEXED" if name == "PrivateFacade" else unrestricted
    expected.update({"filtered.companion": "UNINDEXED", "local.String": False, "origin.String": "DEPENDENCY"})
    expected.update({"included.localClass": False, "cache.sameFile": True, "cache.otherFile": False})
    expected.update({"local.Previous": True, "origin.Previous": "MODULE", "filtered.Previous": "UNINDEXED"})
    # Wire flags are explicit ABI constants. No compiler helper computes these answers.
    concrete, final, opened = 512, 32, 16
    link, markers, implicit_root = 4096, 8192, 16384
    expected_bits = {"Plain": final, "Quiet": final | markers, "Layered": final, "Busy": final,
                     "Stateful": final, "Both": final | markers | implicit_root, "Platform": final,
                     "Standard": opened | link, "Derived": final | link}
    for name, mask in expected_bits.items():
        expected["flags." + name] = concrete | mask
        expected["linked." + name] = expected["cached." + name] = name in ("Standard", "Derived")
    return expected


def shared():
    expected = {"ctor": "<init>()V"}
    # Every retained compact descriptor must independently occur in the emitted JVM class.
    fields = {"small": "getSmall()I", "isReady": "isReady()Z", "title": "getTitle()Ljava/lang/String;",
              "count": "null", "lazyValue": "null", "annotated": "null", "annotatedField": "null"}
    methods = {"self": "self(Lcontract/Descriptor;)Lcontract/Descriptor;", "echo": "echo(J)J",
               "block": "block()V", "share": "share(Ljava/lang/Object;)Ljava/lang/Object;",
               "list": "list(Ljava/util/List;)Ljava/util/List;"}
    for name, descriptor in {"tiny": "B", "letter": "C", "small": "S", "near": "F", "real": "D"}.items():
        methods[name] = f"{name}({descriptor}){descriptor}"
    for name, java in {"items": "Collection", "unique": "Set", "pairs": "Map", "next": "Iterator",
                       "position": "ListIterator"}.items():
        methods[name] = f"{name}(Ljava/util/{java};)Ljava/util/{java};"
    for name in ("decorated", "hidden", "nullable", "constrained", "many", "paused", "lengthOf", "equals", "hashCode", "toString"):
        methods[name] = "null"
    expected.update({"fn." + key: value for key, value in methods.items()})
    expected.update({"prop." + key: value for key, value in fields.items()})
    for name in ("Box", "Hidden", "Singleton", "Wrapped", "Inner"):
        expected["owner." + name] = "null"
    expected["owner.External"] = "getValue()I"
    for phase in ("before", "after"):
        for name in ("left", "right"):
            expected[f"read.{phase}.{name}"] = "get" + name.title() + "()Ljava/lang/String;"
        expected[f"read.{phase}.external"] = "getValue()I"
    expected["read.before.index"] = "getIndex()I"
    expected["read.after.index"] = "null"
    return expected


FAST = ("emission", "batch", "signature", "key")
TYPED = ("compact", "defaults", "inline", "weights", "files", "parts", "lookup", "scope", "shared")
ANSWERS = dict(emission=emission(), batch=batch(), key=keys(),
               signature={f"slots.{n}": n + 1 for n in (1, 2, 31, 32, 127)},
               empty={"typed.empty": 0, "generic.empty": 0, "slots.0": 1},
               compact=compact(), defaults=defaults(), inline=inline(), weights=weights(), lookup=lookup(),
               scope=scope(), shared=shared(), files=files(), parts=parts())

SOURCES = {
    "model/ClassEmission.kt": "emission",
    "plugin/recognition/ReflectionOperation.kt": "key",
    "plugin/optimization/CompactMetadata.kt": "compact",
    "plugin/analysis/DefaultArguments.kt": "defaults",
    "plugin/optimization/MemberLookupFusion.kt": "lookup",
    "plugin/analysis/IndexScope.kt": "scope",
    "plugin/analysis/FileAnalyzer.kt": "files",
    "plugin/analysis/IndexPartitions.kt": "parts",
    "plugin/optimization/SharedReferences.kt": "shared",
}
BATCH_METHODS = {"batchEnd": "batch", "signatureSize": "signature", "canInlineTables": "inline",
                 "payloadSize": "weights", "annotationSize": "weights", "tokenSize": "weights",
                 "registrationSize": "weights", "rowSize": "weights"}


def profile(site):
    if set(site["targets"]) != set(VERSIONS):
        raise ValueError("Both K2 targets are required for an observation")
    paths = {entry["path"] for entry in site["targets"].values()}
    if len(paths) != 1:
        return None
    path = paths.pop()
    root = "compiler/src/commonMain/kotlin/io/heapy/reflekt/"
    if not path.startswith(root):
        return None
    path = path.removeprefix(root)
    if path == "plugin/generation/MetadataBatches.kt":
        return BATCH_METHODS.get(site["method"])
    return SOURCES.get(path)


def evidence_kind(site, name):
    if name in TYPED:
        return "k2_ir"
    if site["method"] == "batchEnd" and "Lkotlin/jvm/functions/Function1;" in site["descriptor"]:
        return "inline_template"
    return "ir_factory" if name in ("batch", "empty", "signature") else "model"


def select(plan, profiles=None, ids=None, positive=False):
    if profiles is not None and ids is not None:
        raise ValueError("Select profiles or individual sites")
    if profiles is None and ids is None:
        profiles = FAST
    names = []
    if profiles is not None:
        names = [name for choice in profiles for name in {"fast": FAST, "typed": TYPED}.get(choice, [choice])]
        if not names or len(set(names)) != len(names) or set(names) - ANSWERS.keys():
            raise ValueError("Unknown, empty or repeated component profile")
        if "empty" in names and len(names) > 1:
            raise ValueError("Run empty boundaries separately from primary inputs")
    elif not ids or len(ids) != len(set(ids)):
        raise ValueError("Expected distinct current site IDs")
    sites = {s["id"]: s for s in plan["sites"] if s["scope"] == "body"}
    if (plan["population"] != "full" or plan["versions"] != list(VERSIONS)
            or sorted(sites) != plan["selected"] or len(sites) != sum(s["scope"] == "body" for s in plan["sites"])):
        raise ValueError("Incomplete compiler inventory")
    rows = {}
    for slot, key in enumerate(plan["selected"]):
        site = sites[key]
        name = profile(site)
        if names == ["empty"] and name in ("batch", "signature"):
            name = "empty"
        if name is None or ids is not None and key not in ids:
            continue
        if names and name not in names:
            continue
        rows[key] = dict(site, slot=slot, profile=name, evidence=evidence_kind(site, name))
    if ids is not None and set(ids) != rows.keys():
        raise ValueError("Unsupported, ineligible or stale candidate ID")
    if profiles is not None and {row["profile"] for row in rows.values()} != set(names):
        raise ValueError("At least one requested profile has no component sites")
    if positive and {row["profile"] for row in rows.values()} not in ({"lookup"}, {"scope"}, {"parts"}):
        raise ValueError("Select lookup, scope or parts alone for the separate positive input")
    return rows


def answers(name, positive):
    if not positive:
        return ANSWERS[name]
    if name == "lookup":
        return lookup(True)
    if name == "scope":
        return scope(True)
    if name == "parts":
        return {key: value for key, value in parts().items() if key != "parts.over"}
    raise ValueError(f"No separate positive input for {name}")


def program(name, positive=False):
    if name == "parts":
        return "\n".join(["package contract.π" + "q" * 202, *(f"class {c}" for c in CLASSES),
                          *(f"val {p} = 1" for p in PROPERTIES), *(f"fun {f}() = 2" for f in FUNCTIONS)])
    template = Path(__file__).with_name(name.title() + ".kt")
    source = template.read_text()
    if positive and name == "lookup":
        return source.split("// Negative examples", 1)[0]
    if name == "defaults":
        functions = []
        for n in (31, 32, 33):
            parameters = ", ".join(f"p{k}: Int" for k in range(1, n + 1))
            functions.append(f"open suspend fun mask{n}({parameters} = 100): Int = p{n}")
        source = source.replace("// additional suspend overloads here", "\n    ".join(functions))
    if name == "inline":
        source = source.replace("/* repeated */", ", ".join(['"value"'] * 1025))
    return source


def descriptors():
    result = set()
    for key, value in ANSWERS["shared"].items():
        if value == "null":
            continue
        if key == "owner.External" or key.endswith(".external"):
            owner = "contract/peer/External"
        elif key.startswith("read."):
            owner = "contract/Reads"
        else:
            owner = "contract/Descriptor"
        result.add(owner + "." + value)
    return result


def check_descriptors(actual):
    missing = descriptors() - set(actual)
    if missing:
        raise ValueError(f"Expected JVM methods missing from ordinary compiler output: {sorted(missing)}")
