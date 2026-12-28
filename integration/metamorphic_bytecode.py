"""Verify optional transformations on fixed laws with known optimization opportunities."""
import re
import subprocess
from zipfile import ZipFile

from optimization_matrix import PASSES, variants

CLASS = "io/heapy/reflekt/runtime/ClassOperationsKt."
LITE = "io/heapy/reflekt/lite/LiteKt."
LITE_CLASS = "kotlinx/reflect/lite/KClass."
SHARED = "io/heapy/reflekt/invocation/SharedReferencesKt."


def calls(body):
    return re.findall(r"(?m)^\s+\d+:\s+invoke(?:virtual|static|interface)\s+[^\n]*"
                      r"// (?:InterfaceMethod|Method) ([\w/$]+\.\w+):", body)


def verify_paths(mode, listing):
    enabled = variants()[mode]
    covered = set()

    def active(name):
        covered.add(name)
        return name in enabled

    def check(location, actual, expected):
        if actual != expected:
            raise ValueError(f"{mode}/{location}: expected {expected}, found {actual}")

    parts = re.split(r"(?m)^\S[^\n]*\bclass generated\.p0\.([^\s]+)[^\n]*\{$", listing)
    classes = dict(zip(parts[1::2], parts[2::2]))
    check("class inventory", len(classes), len(parts[1::2]))

    def law(api, name):
        # Resolve the lambda from its observation label. Ordinals can change between compilers.
        owner = api + "0Kt"
        pattern = r"// String " + re.escape(name) + r"\n\s+\d+:\s+new\s+#\d+\s+// class generated/p0/(\S+)"
        targets = re.findall(pattern, classes.get(owner, ""))
        check(f"{api}.{name} lambda", len(targets), 1)
        body = classes.get(targets[0], "").partition(" invokeSuspend(java.lang.Object);")[2].partition("\n\n")[0]
        if not targets[0].startswith(owner + "$") or not body:
            raise ValueError(f"{mode}/{api}.{name}: no executable body for {targets[0]}")
        return calls(body)

    # Each law observes one literal and one dynamic class. Full uses the same helper
    # for the dynamic isFinal and isOpen reads. Lite has a separate isOpen call.
    folded = active("CONSTANT_FOLDING")
    for api, flag, dynamic in (("Full", CLASS + "indexedClassFlag", 2), ("Lite", LITE_CLASS + "isFinal", 1)):
        check(f"{api}.modifiers", law(api, "modifiers").count(flag), dynamic + int(not folded))

    fused = active("MEMBER_LOOKUP_FUSION")
    direct = active("DIRECT_INVOCATION")
    for name in ("lookup", "throws.receiver", "throws.argument", "construct"):
        # A direct target requires a fused lookup. Lite only fuses named members.
        kind = "Constructor" if name == "construct" else "Member"
        ordinary = CLASS + "indexedClassValue"
        single, target = CLASS + "indexedSingle" + kind, CLASS + "indexed" + kind + "Target"
        expected = (target if direct else single) if fused else ordinary
        check(f"Full.{name}", [c for c in law("Full", name) if c in (ordinary, single, target)], [expected])
        if name != "construct":
            members, lookup = LITE_CLASS + "getMembers", LITE + "liteSingleMember"
            check(f"Lite.{name}", [c for c in law("Lite", name) if c in (members, lookup)],
                  [lookup if fused else members])

    properties, literal = CLASS + "indexedClassValue", "kotlin/collections/CollectionsKt.listOf"
    check("Full.property", [c for c in law("Full", "property") if c in (properties, literal)],
          [literal if active("QUERY_SPECIALIZATION") else properties])

    # Both surfaces share a provider. Require real method instructions inside its classes.
    providers = [body for name, body in classes.items() if name.startswith("ReflektIndex_")]
    if not providers:
        raise ValueError(f"{mode}: no generated provider")
    invoked = set(calls("\n".join(providers)))
    compact = "io/heapy/reflekt/metadata/MetadataBuilder.plainParameter"
    check("provider.plainParameter", compact in invoked, active("COMPACT_METADATA"))
    shared = active("SHARED_REFERENCES")
    for method in ("sharedFunctionReference", "sharedProperty"):
        check(f"provider.{method}", SHARED + method in invoked, shared)
    check("pass inventory", sorted(covered), sorted(PASSES))


def check_activation(project, mode):
    jar = project / mode / "build/bundle" / f"{mode}.jar"
    with ZipFile(jar) as archive:
        owners = [n[:-6].replace("/", ".") for n in archive.namelist()
                  if n.endswith(".class") and n.startswith(("generated/p0/Full0Kt", "generated/p0/Lite0Kt",
                                                           "generated/p0/ReflektIndex_"))]
    text = subprocess.check_output(["javap", "-p", "-c", "-classpath", str(jar), *owners], text=True)
    try:
        verify_paths(mode, text)
    except ValueError:
        (project / f"{mode}.bytecode").write_text(text)
        raise
