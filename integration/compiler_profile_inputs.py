"""Source fixtures, compiler inputs and independently specified application responses."""
from compiler_mutation.plan import ROOT, TOOLS, file_hash


FIXTURES = ROOT / "integration/compiler_oracles"
FALLBACK = ROOT / "fallback/src/main"
OUTER = ROOT / "integration/app/src/main/kotlin/OuterDefaults.kt"
CATALOG = ROOT / "portable/catalog/src/commonMain/kotlin/Catalog.kt"
ADAPTER = FALLBACK / "kotlin/io/heapy/reflekt/fallback/FullFallback.kt"
SERVICE = FALLBACK / "resources/META-INF/services/io.heapy.reflekt.platform.PlatformFallback"
# Producer, optional unmodified caller, entrypoint, and an independently specified response.
PROFILES = {
    "wide-signature": ("MatrixQueries", None, "boundary.MatrixQueriesKt", "packet.shape|8|true|true|8:done"),
    "array-roles": ("ArrayRoles", None, "boundary.ArrayRolesKt",
                    "annotation.abi|[]|[COLD, WARM]|0|[Ljava.lang.Class;|true"),
    "generic-key": ("GenericOwner", None, "boundary.GenericOwnerKt", "generic.owner|[T:false]|[T:false]|hello"),
    "reified": ("GenericAccess", None, "boundary.GenericAccessKt",
                "reified.shapes|[token:[true]]|[count:[], token:[true]]|[alias]|1:ok|1:2"),
    "module": ("ModuleQueries", None, "boundary.ModuleQueriesKt",
               "module.queries|[[Ljava.lang.String;|[Branch, Factory, Leaf]|[Branch, Leaf]|ambiguous|wide:code"),
    "java-owners": ("JavaOwners", None, "boundary.JavaOwnersKt",
                    "java.owners|[Any, Callable, Runnable]|[0, 0, 1]|[call, run]|2:2|0"),
    "restricted": ("Restricted", None, "boundary.RestrictedKt",
                   "restricted.shapes|[secret]|[delayed:true, lengthCopy:true, number:true]|true|PRIVATE|"
                   "[boundary.Internal, boundary.Middle, kotlin.Any]"),
    "binary-slots": ("BinarySlots", None, "boundary.SlotQueriesKt", "binary.slots|Hidden|visible|ambiguous"),
    "compound": ("Compound", None, "kotlinx.reflect.lite.foreign.CompoundKt", "report.compound|2|true|OK|empty"),
    "spelling": ("Spelling", None, "boundary.SpellingKt",
                 "annotation.spelling|@boundary.Space(name=\"line\\n\")|@boundary.Symbol(symbol='\\t')|[]|[fresh, fresh, fresh]"),
    "dispatch": ("Dispatch", None, "kotlinx.reflect.lite.DispatchKt", "dispatch.calls|true|1|5|8|true|17|action"),
    "bridges": ("Bridges", None, "boundary.BridgesKt", "method.bridges|[get, nativeFlag, render, scale]|"
                "[CharSequence, Comparable]|[null, 6, two]|[3, 8.0, 5.0]|true:12|6:true"),
    "links": ("Links", None, "boundary.LinksKt", "binary.links|[Any, Library, Marker]|[List<Int>]|"
              "[local, remote]|remote|true:true|9:true:true:false:4|id"),
    "accessors": ("Accessors", None, "boundary.AccessorsKt",
                  "accessors.read|false:open:false|L:false:value:true|2|7|[tag]"),
    "abstract": ("Abstract", None, "boundary.AbstractKt", "class.creation|"
                 "[abstract, denied, abstract, required, denied]|[abstract, sealed, abstract fun, final value, "
                 "final inner, open, final companion, final data]"),
    "binary-arrays": ("ArrayDefaults", None, "boundary.ArrayDefaultsKt",
                      "binary.arrays|[Ljava.lang.String;/[[I:[Ljava.lang.String;:"
                      "[[[Ljava.lang.String;/[I, [[I/[Ljava.lang.Integer;]|[[[I"),
    "scope": ("Scoped", None, "boundary.ScopedKt", "scope.prefix|"
              "[Branch, Child, Factory, Holder, Lists, Parent, Selected, Tag, Uses]|[indexed]|[id, required]|true|"
              "[channels, cursor, dictionary, letters, names, stream]"),
    "private-table": ("PrivateOwner", None, "boundary.PrivateQueriesKt",
                      "binary.private-table|[PRIVATE, PUBLIC]|PRIVATE|[Hidden, Nested]|Hidden|[id, secret]|"
                      "[extension]|[shout]|concealed:visible|ambiguous"),
    "payload": ("Payload", None, "boundary.PayloadKt", "payload.tables|true:true|true:true|"
                "[first=1, middle=2, tail=3]|[false:false, true:true, false:false]"),
    "creation": ("Creation", None, "boundary.CreationKt", "binary.creation|default|rejected|mixed|rejected"),
    "defaults": ("Defaults", None, "boundary.DefaultsKt",
                 "annotation.defaults|[]|[COLD, WARM]|Hidden:Hidden|0|INTERNAL|boundary.Row|[COLD, WARM]|WARM|[entries]"),
    "generic": ("Generic", None, "boundary.GenericKt",
                "generic.tokens|[In:IN:CharSequence, Out:OUT:Number, Key:INVARIANT:Comparable]|T:true:true|true:true:IN|"
                "[[Ljava.lang.Comparable;|true|[Out, T]|(7, 3)|[9]|false"),
    "slots": ("Slots", None, "boundary.SlotsKt",
              "context.slots|[null, null, count, prefix]|row/5|$context-String:k|"
              "[INSTANCE, CONTEXT, EXTENSION_RECEIVER, VALUE]|start:end|[null, unit]|[null, unit]|18"),
    "handles": ("Handles", None, "boundary.HandlesKt", "handles.read|test|test|3:10|2|false:false|6:15|15"),
    "catalog": ("CatalogQueries", None, "boundary.CatalogQueriesKt",
                "catalog.queries|[Data, UnitTask]|[Data, UnitTask]|true|row|true|boundary.Group.Data|[Data, UnitTask]|true"),
    "enums": ("Enums", None, "boundary.EnumsKt", "enum.operations|PUBLIC|1|OUT|0|true"),
    "foreign": ("ForeignEnum", None, "kotlinx.reflect.lite.foreign.ForeignEnumKt", "enum.foreign|7|true"),
    "outer": ("OuterArguments", None, "boundary.OuterArgumentsKt",
              "outer.defaults|true|Ar1|C?|[r2, B, BC?, D]|AAr1Cr3|[1, 2, 3]"),
    "outer-local": ("OuterLocal", None, "boundary.OuterLocalKt", "outer.local|ABC/local|ABC/local"),
    "selectors": ("Selectors", None, "boundary.SelectorsKt", "selector.name|left|1|[left, right]|no match"),
    "partitions": ("Parts", "PartitionCaller", "boundary.PartitionCallerKt",
                   "index.parts|[First, Last]|97|4656|true"),
    "related": ("Related", None, "boundary.RelatedKt",
                "index.related|[written]|true|[Named, Nested]|Named|[code]|8|4"),
    "masks": ("Masks", None, "boundary.MasksKt", "mask.inherited|31|47|55"),
    "classes": ("Library", "Consumer", "boundary.ConsumerKt", "binary.descendants|1|[boundary.Draft, boundary.Ready]"),
    "arguments": ("Functions", "FunctionCaller", "boundary.FunctionCallerKt", "binary.arguments|[join[parts], keep[value]]"),
    "diagnostics": ("Diagnostics", None, "kotlinx.reflect.lite.foreign.DiagnosticsKt", "diagnostic.values|15"),
    "portable": ("Local", None, "boundary.LocalKt", "portable.local|[]"),
    "js": ("PortableJs", None, "node", "portable.js|1|1"),
    "lite-shadow": ("LiteShadow", None, "kotlinx.reflect.lite.jvm.LiteShadowKt", "lite.shadow|true|true|1"),
    "lite": ("Lite", None, "boundary.LiteKt", "lite.literal|false|1"),
    "serialization": ("Serializable", None, "boundary.SerializableKt",
                      "serialization.parameters|[[INSTANCE, VALUE, VALUE, VALUE]]"),
    "literals": ("Literals", None, "boundary.LiteralsKt", "literal.metadata|[Named, Nested]|Named|[written]|[mutable]"),
    "hidden": ("Owner", None, "boundary.LookupKt", "binary.private|[hidden, visible]|visible|1"),
    "inherited": ("Inherited", None, "boundary.InheritedKt", "binary.inherited|[remote]"),
}
PROFILES["related-indexed"] = PROFILES["related"]
PROFILES["creation-full"] = PROFILES["creation"]
PROFILE_NAMES = PROFILES.keys() | {"suite"}
ADDITIONAL_SOURCES = {"outer": OUTER, "module": FIXTURES / "ModuleTypes.kt"}
LITE_PROFILES = {"lite", "lite-shadow"}
ADAPTER_PROFILES = LITE_PROFILES | {"serialization"}
FOLLOW_UP = {"hidden": "Lookup", "private-table": "PrivateQueries", "binary-slots": "SlotQueries"}
INCLUDES = {name: "boundary.Sentinel" for name in (*FOLLOW_UP, "literals", "links", "spelling")}
INCLUDES["scope"] = "|".join("boundary." + name for name in (
    "Parent", "Tag", "Uses", "Holder", "Branch", "Nodes.*", "Selected", "Lists", "included", "limited", "delegated", "indexed",
))
PARTIAL = {*FOLLOW_UP, "inherited", "creation-full", "restricted", "reified"}
LIBRARIES = {"inherited": TOOLS / "Library.kt", "creation": FIXTURES / "BinaryConstructors.kt"}
LIBRARIES["creation-full"] = LIBRARIES["creation"]
LIBRARIES["links"] = LIBRARIES["inherited"]
LIBRARIES["binary-arrays"] = FIXTURES / "BinaryArrays.kt"


def units(name):
    source = PROFILES[name][0]
    return [source, FOLLOW_UP[name]] if name in FOLLOW_UP else [source]


def dependencies(root, name):
    return [root / (LIBRARIES[name].stem + "-external")] if name in LIBRARIES else []


def partition_source():
    # Cross the 96 declarations per provider limit with all three declaration kinds.
    header = "package boundary\nclass First\nclass Last\nval flag = true\n"
    return header + "".join(f"fun entry{i}() = {i}\n" for i in range(97))


def payload_source():
    # Separate the cost of one large array from the combined cost of two smaller arguments.
    def numbers(start, end):
        return ",".join(map(str, range(start, end)))
    annotations = (f"@Series({numbers(0, 1025)})\n"
                   f"@Halves([{numbers(0, 512)}], [{numbers(512, 1025)}])\n")
    return ((FIXTURES / "Payload.kt").read_text() + "\n" + annotations +
            "class Chunk {\nfun first() = 1\n" + annotations + "fun middle() = 2\nfun tail() = 3\n}\n")


def matrix_source():
    # Eight parameters with 64 nested array types cross the 1,024-token signature boundary.
    variables = ", ".join(f"T{i}" for i in range(64))
    arguments = ", ".join(["Array<Int>", "Array<String?>"] * 32)
    return ((FIXTURES / "MatrixQueries.kt").read_text() + f"\nclass Matrix<{variables}>\n"
            f"typealias Shape = Matrix<{arguments}>\n")


GENERATORS = {"Parts": partition_source, "Payload": payload_source, "MatrixQueries": matrix_source}


def source_hashes(extra=()):
    runner = ROOT / "integration"
    files = {ADAPTER, SERVICE, CATALOG, *ADDITIONAL_SOURCES.values(), *LIBRARIES.values(),
             *FIXTURES.glob("*.kt"), *extra}
    for name in ("audit", "profile_inputs", "profile_diagnostics", "observability"):
        files.add(runner / f"compiler_{name}.py")
    return {p.relative_to(ROOT).as_posix(): file_hash(p) for p in sorted(files)}
