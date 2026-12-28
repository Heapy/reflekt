"""Choose complementary inputs using the source operation and the current paired coverage map."""
from collections import defaultdict
from pathlib import Path
import re

from compiler_profile_inputs import PROFILES, units

# Order by what a program can observe, never by mutation ID or a previous score. More specific
# rules come first. A preferred input is usable only if the instrumented controls on both K2s hit.
RULES = (
    (r"ReflectionRecognizer\.enumOperation", "enums foreign"),
    (r"ReflectionRecognizer\.belongsTo", "lite-shadow dispatch"),
    (r"ReflectionRecognizer\.|ReflectionOperation\.|OperationRegistry\.", "dispatch enums lite-shadow compound"),
    (r"CoverageReport\.|ReflectionLowering\.", "compound links dispatch enums"),
    (r"MemberLookupFusion\.", "selectors links"),
    (r"\.(liteLiteral|javaLiteral|getLite|liteAvailable)", "lite lite-shadow"),
    (r"\.(hasPrivateDefault|publish|hiddenCreator|blockedQueries)", "binary-slots private-table hidden"),
    (r"\.(mayMissInterface|local)$|ParentGenerator\.", "inherited links java-owners"),
    (r"\.(isRuntimeAnnotation|annotationConstructor)|AnnotationAccess\.", "array-roles defaults spelling"),
    (r"BinaryAnnotationArrays\.", "binary-arrays defaults"),
    (r"Annotation", "array-roles spelling defaults binary-arrays"),
    (r"\.(abstractCreation|modifierBits|companionDeclaration)", "abstract related-indexed enums"),
    (r"\.(defaultConstructor|constructorsFor|factory|indexCovers)", "related-indexed hidden creation"),
    (r"IncrementalFacts\.", "hidden binary-slots private-table"),
    (r"IndexScope\.", "scope inherited hidden"),
    (r"IndexPartitions\.|IndexGenerator\.", "partitions scope"),
    (r"MetadataPayloads\.|MetadataBatches\.", "payload wide-signature partitions"),
    (r"GenericTokens\.|TypeAnalyzer\.", "generic generic-key wide-signature reified"),
    (r"Portable\.", "catalog portable"),
    (r"OuterReceivers\.", "outer-local outer"),
    (r"DefaultArguments\.|InvokerGenerator\.|IndexedCallGenerator\.", "masks outer slots"),
    (r"Reference|SuspendViews\.", "handles bridges accessors"),
    (r"ParameterLayout\.|CallableModifiers\.", "slots reified bridges"),
    (r"AccessibilityAnalyzer\.|AccessorEmission\.", "restricted accessors private-table"),
    (r"ClassAnalyzer\.|LiteralAnalyzer\.|ReflectionResolver\.", "related-indexed private-table abstract"),
    (r"CallableAnalyzer\.(analyzeCallables|coversMembers)", "related-indexed hidden related"),
    (r"CallableAnalyzer\.|QuerySpecialization\.", "related scope hidden"),
    (r"CallableMetadataGenerator\.|MetadataGenerator\.|CompactMetadata\.", "slots defaults bridges"),
    (r"ConstantFolding\.|ConstantGenerator\.", "enums abstract"),
)
PREFERENCES = [(re.compile(pattern), names.split()) for pattern, names in RULES]


def plan_inputs(table, profiles, limit, coverage=None):
    """For ambiguous sites, favor a profile exercising nearby branches.

    Within an operation family use its independently checked external responses first. For
    additional slots prefer unseen paths in the same file over another near-identical input.
    """
    if any(set(names) - PROFILES.keys() for _, names in PREFERENCES):
        raise ValueError("A preferred profile no longer exists")
    files = defaultdict(lambda: defaultdict(set))
    order = {p: i for i, p in enumerate(profiles)}
    for row in coverage if coverage is not None else table:
        scope = Path(row["source"][0].rsplit(":", 1)[0]).stem
        for profile in row["paired"]:
            files[scope][profile].add(row["slot"])
    for row in table:
        if not row["paired"]:
            continue
        scope = Path(row["source"][0].rsplit(":", 1)[0]).stem
        target = scope + "." + row["method"]
        inputs = files[scope]
        touched = set()
        preferred = next((names for rule, names in PREFERENCES if rule.search(target)), [])
        options = set(row["paired"]) - {"suite"}
        # Pair a focused input with the fresh multi-probe program before trying more narrow variants.
        if "suite" in row["paired"] and (not options or not options.intersection(preferred)):
            row["planned"].append("suite")
            touched.update(inputs["suite"])
        while options and len(row["planned"]) < limit:
            def priority(name):
                return (preferred.index(name) if name in preferred else len(preferred),
                        -len(inputs[name] - touched), len(units(name)), order[name])

            choice = min(options, key=priority)
            row["planned"].append(choice)
            touched.update(inputs[choice])
            options.remove(choice)
            if "suite" in row["paired"] and len(row["planned"]) == 1 and limit > 1:
                row["planned"].append("suite")
                touched.update(inputs["suite"])
