"""Choose complementary inputs using the source operation and the current paired coverage map."""
from collections import defaultdict
from pathlib import Path
import re

from compiler_profile_inputs import PROFILES, units

# Order by what a program can observe, never by mutation ID or a previous score. More specific
# rules come first. A preferred input is usable only if the instrumented controls on both K2s hit.
RULES = (
    (r"^ReflectionOrder\.sortMembers$|^MemberOrder\.getMembersByMetadataName$", "route-order"),
    (r"IndexScope\.(hiddenMember|inheritedBy|missingInternals|overridingDeclarations)$",
     "internal-paths menu-registry related-indexed inherited"),
    (r"CallableAnalyzer\.requiresParent$", "internal-paths unindexed-members related-indexed inherited"),
    (r"IncrementalLookups\.ancestry$", "java-history"),
    (r"IncrementalLookups\.record$|^AnnotationAccess\.record(\$.*)?$", "retention-history header-history java-history literals"),
    (r"ReflectionResolver\.getNeedsBridge$", "revoked-defaults related-indexed private-table abstract"),
    (r"ReflectionResolver\.resolve$", "migration class-queries projected-keys related-indexed dispatch"),
    (r"OperationRegistry\.classes$", "migration related-indexed dispatch"),
    (r"ReflectionRecognizer\.surface$", "product owned dispatch migration"),
    (r"ReflectionRecognizer\.recognize$", "dispatch-views owned dispatch migration"),
    (r"OperationRegistry\.classQuery$", "dispatch-views dispatch enums lite-shadow compound"),
    (r"OperationRegistry\.(extension|classQuery\$full)$", "dispatch packet-edges enums lite-shadow compound"),
    (r"ReflectionRecognizer\.enumOperation", "enums foreign"),
    (r"ReflectionRecognizer\.belongsTo", "command-factory feature-flags lite-owners lite-shadow dispatch"),
    (r"^ReflectionOperation\.getMayFallback$", "access-grants accessors lite-shadow revoked-defaults"),
    (r"ReflectionRecognizer\.(signature|classifierName)$", "command-factory dispatch enums lite-shadow"),
    (r"ReflectionRecognizer\.|ReflectionOperation\.|OperationRegistry\.", "dispatch enums lite-shadow compound"),
    (r"ReflectionLowering\.needsKey$", "source-keys handles links"),
    (r"ReflectionLowering\.resolve$", "origin-queries compound links dispatch enums"),
    (r"ReflectionLowering\.(literalPlan|fuse)$", "exact-lookup unindexed-members links related"),
    (r"QuerySpecialization\.specialize$", "compatibility exact-lookup hidden packet-edges links related"),
    (r"ReflectionLowering\.visitCall$", "compatibility migration exact-lookup compound handles links"),
    (r"ReflectionLowering\.analyzeLiteral$", "compatibility migration compound handles links"),
    (r"CoverageReport\.|ReflectionLowering\.", "compound links dispatch enums"),
    (r"MemberLookupFusion\.(named|isSingle|analyze)$", "exact-lookup aliases selectors links"),
    (r"MemberLookupFusion\.", "selectors links"),
    (r"LiteralAnalyzer\.getLite$", "feature-flags lite lite-shadow"),
    (r"\.(liteLiteral|javaLiteral|getLite|liteAvailable)", "lite lite-shadow"),
    (r"QuerySpecialization\.invocation$", "compatibility links related"),
    (r"ClassAnalyzer\.hasAccessibleCompanionField$", "compatibility creator-rows links related"),
    (r"ClassAnalyzer\.modifierBits$", "abstract creator-rows release-parents related-indexed enums"),
    (r"ClassAnalyzer\.defaultConstructor$", "hidden rejections creator-rows related-indexed creation"),
    (r"ParentGenerator\.live$", "compatibility channels inherited links"),
    (r"ClassAnalyzer\.(referencesClass|needsAnnotationAccessor(\$.*)?)$", "message-formats columns binary-slots spelling"),
    (r"ClassAnalyzer\.hasPrivateDefault$", "published-defaults columns binary-slots spelling"),
    (r"^ClassAnalyzer\.hasPrivateOwner(\$.*)?$", "local-rows related-indexed abstract columns"),
    (r"^IncrementalFacts\.getAnnotationAccessor$", "published-defaults nested-defaults columns defaults"),
    (r"^IncrementalFacts\.readers$", "pickup published-defaults creator-rows freight compatibility classes"),
    (r"^NestedAnnotationReaders\.(call|build)$|^IncrementalFacts\.getNestedReader$"
     r"|^(FileAnalyzer|AnnotationAccess)\.needsHeaderReader$|^OverloadHeaders\.|^SignatureHeaders\.getForEnumeration$"
     r"|^LiteralCallGenerator\.replacement$|^FileAnalyzer\.collect$",
     "pickup freight compatibility classes published-defaults message-formats shelf published-types"),
    (r"IncrementalFacts\.(missing|supplies(\$covered)?)$", "parent-rows local-rows"),
    (r"IncrementalFacts\.(memberMask|blocks)$", "stored private-table hidden local-rows"),
    (r"IncrementalFacts\.blockedQueries$", "creator-rows stored private-table hidden parent-rows"),
    (r"^IncrementalFacts\.publish$", "creator-rows marker-edges private-table binary-slots hidden parent-rows"),
    (r"^IncrementalFacts\.hiddenCreator$", "creator-rows binary-slots private-table hidden parent-rows"),
    # A frozen provider reader can distinguish unavailable members from a partial inherited list.
    (r"^IncrementalFacts\.record$", "menu-registry binary-slots marker-edges parent-rows"),
    (r"PortableJvmTokens\.(publish|publishAnnotations(?:\$.*)?|savedAnnotations|restore)$",
     "portable-tags portable-binary portable-views catalog"),
    (r"TypeAnalyzer\.(extensionMarker|hasTypeMarkers)$", "receiver-types route-order hierarchy generic"),
    (r"ParentGenerator\.(markedEdge(\$.*)?|typeToken)$", "receiver-types channels hierarchy generic"),
    (r"TypeAnalyzer\.(hasFlexibleArrayElements|containsFlexibleArray)$", "java-arrays generic platform-types receiver-types"),
    (r"GenericTokens\.(array|arrayClassType)$", "array-bounds generic java-arrays generic-registry"),
    # Compare declared collection and bottom types with independent Kotlin type literals.
    (r"GenericTokens\.classToken$", "generic collection-views generic-registry java-arrays definite receiver-types"),
    (r"GenericTokens\.(declare|token|signatureToken)$",
     "generic generic-registry generic-key platform-types definite wide-signature reified"),
    (r"TypeAnalyzer\.redundantProjection$", "projection-views java-bounds java-arrays generic"),
    (r"GenericTokens\.registeredType$", "projection-views java-arrays generic"),
    (r"InheritedTypes\.(erasedKotlinType|reflectedType)$|TypeAnalyzer\.isFlexibleNullability$",
     "kotlin-relays platform-types raw-types"),
    (r"TypeAnalyzer\.(isRawJavaType|hasRawJavaParent|isNullableRawBound|mentions)$"
     r"|InheritedTypes\.(rawProjection|rawBound)$", "raw-types kotlin-relays platform-types java-arrays"),
    (r"InheritedTypes\.(inheritedSignature|withInheritedVariance)$",
     "java-bounds java-arrays platform-types projection-views generic receiver-types"),
    (r"^(InheritedDeclaration|ParameterLayout)\.invocationTarget$",
     "erased-gauges method-owners numeric-slots kotlin-relays"),
    (r"ParameterLayout\.differentErasure$", "erased-gauges numeric-slots platform-types kotlin-relays java-arrays slots"),
    (r"^InheritedTypes\.bindings$", "platform-types text-relays kotlin-relays java-arrays slots"),
    (r"InheritedTypes\.(javaType|inheritedType|resolve)$|InheritedDeclaration\.inheritancePath",
     "platform-types kotlin-relays java-arrays slots"),
    (r"CallableMetadataGenerator\.signatureTokens$", "receiver-types platform-types java-arrays slots generic"),
    (r"^MetadataGenerator\.emitEnumStatics$", "array-roles route-order member-contract defaults"),
    (r"^DefaultMemberVisitor\.getInternalEnumEntriesGetter$", "member-contract defaults array-roles"),
    # Inspect visibility without invoking a method if the intersection changed its access.
    (r"^CallableMetadataGenerator\.intersectionFlags$", "intersections member-contract actions bridges"),
    (r"^CallableMetadataGenerator\.register$", "static-orders mail-annotations slots defaults bridges"),
    (r"^CompactMetadata\.hasStandardAnyParameters$", "courier-calls slots defaults bridges"),
    (r"^CallableMetadataGenerator\.emitAnyMethod$", "member-contract courier-calls intersections route-registry slots"),
    (r"^CallableMetadataGenerator\.registrationFlags$", "member-contract intersections route-registry array-roles slots defaults"),
    (r"^CallableMetadataGenerator\.generate$", "member-contract intersections route-registry slots defaults"),
    # A class without generic methods exposes a repeated declaration through its type parameter count.
    (r"^CallableMetadataGenerator\.emitFull$",
     "catalog-keys facts class-queries platform-types route-registry slots defaults bridges"),
    # Frozen discovery can return an empty member list even when the ordinary caller needs fallback.
    (r"^MetadataGenerator\.generate(\$|$)", "generic-registry local-rows array-roles slots defaults bridges"),
    (r"^MetadataGenerator\.emitMembers(\$|$)", "member-contract menu-registry route-registry slots defaults"),
    (r"^CallableMetadataGenerator\.emitParameters\$", "binary-arguments dispatch-orders slots defaults bridges"),
    (r"^MetadataGenerator\.emitConstructors(\$|$)", "menu-registry member-contract slots defaults"),
    (r"^MetadataGenerator\.emitClassFacts$", "route-order slots defaults bridges"),
    (r"^MetadataGenerator\.emitRows(\$|$)", "menu-registry slots defaults bridges"),
    # The replacement introduces a method consuming the type bound by an already compiled subclass.
    (r"^MetadataGenerator\.emitValueArguments$", "invoice-defaults defaults store-providers batch-fields"),
    (r"^MetadataGenerator\.emitProperty(\$|$)", "member-contract menu-registry slots defaults reified internal-paths"),
    (r"^CallableMetadataGenerator\.emitParameter$", "member-contract erased-gauges slots defaults"),
    (r"^CallableMetadataGenerator\.emitGetterAnnotations$", "member-contract slots defaults"),
    (r"^MetadataGenerator\.emitNestedHeaders$|^TypeAnalyzer\.nestedTypes$|^ClassAnalyzer\.companionDeclaration$",
     "store-providers service-discovery creator-rows abstract related-indexed enums"),
    (r"TypeAnalyzer\.readOnlyClass$", "collection-views hierarchy generic"),
    (r"TypeAnalyzer\.parents$", "parent-shapes hierarchy generic"),
    (r"TypeAnalyzer\.collect\$visit$", "hierarchy parent-shapes generic inherited"),
    (r"^TypeAnalyzer\.branches$", "packet-edges channels compatibility links hierarchy generic inherited"),
    (r"^ParentGenerator\.lower$", "packet-edges job-index hierarchy compatibility generic inherited links"),
    (r"TypeAnalyzer\.(collect|relatedClasses)$|ParentGenerator\.typed$",
     "packet-edges compatibility hierarchy generic inherited links"),
    (r"ParentGenerator\.rows$", "compatibility hierarchy generic inherited links"),
    (r"ParentGenerator\.branches$", "compatibility links inherited java-owners"),
    (r"ParentGenerator\.erased$", "hierarchy channels generic inherited links"),
    (r"TypeAnalyzer\.", "hierarchy generic inherited links"),
    (r"\.(mayMissInterface|local)$|ParentGenerator\.", "inherited links java-owners"),
    # Check the annotation as a value independently of invoking each replacement getter.
    (r"^MetadataGenerator\.(emitDefaults|defaultReader)$|^AnnotationFactory\.orderedDefaults(\$.*)?$",
     "live-policy defaults route-contract array-roles"),
    (r"^AnnotationInstance\.generate$", "array-roles spelling route-contract defaults"),
    # A class header can initialize an overridden enum before the annotation reader runs.
    (r"^AnnotationGenerator\.(initialize|overriddenDefaults)$", "market-local market-refresh live-policy array-roles defaults"),
    (r"^AnnotationGenerator\.argumentsOf$", "live-policy parcel-order offer-page schema-update array-roles spelling defaults"),
    # A replacement annotation can change the default of an omitted argument.
    (r"^AnnotationGenerator\.defaultValue$", "invoice-defaults spelling defaults binary-arrays"),
    (r"^AnnotationGenerator\.instance$",
     "live-policy hub-upgrade offer-page schema-update array-roles transit-labels spelling defaults"),
    (r"^AnnotationGenerator\.visitExpression$", "hub-upgrade indexed-layout spelling binary-arrays defaults"),
    (r"^AnnotationFactory\.annotationFactory$|^AnnotationGenerator\.construct$|^AnnotationAccess\.hasAnnotationFactory$",
     "schema-update indexed-layout hub-upgrade defaults"),
    (r"^AnnotationAccess\.constructor$", "class-queries local-rows array-roles defaults spelling"),
    (r"^AnnotationAccess\.(classLookup|hasParentArguments)$",
     "service-discovery stock class-queries shelf published-types release-parents replacement mail-annotations array-roles defaults spelling"),
    (r"^ClassAnalyzer\.hasClassAnnotationTable$|^SignatureHeaders\.|^AnnotationAccess\.signatureHeaders(\$.*)?$"
     r"|^MetadataGenerator\.emitSignatureHeaders$",
     "service-discovery class-queries shelf published-types release-parents replacement mail-annotations array-roles defaults spelling"),
    (r"^IndexScope\.classModifiers$",
     "lite-parents replacement class-queries service-discovery published-types release-parents scope inherited"),
    (r"^AnnotationAccess\.inspectHierarchy$",
     "service-discovery release-parents published-types class-queries replacement scope inherited"),
    (r"^LiteralAnalyzer\.getAnnotationLookup$",
     "service-discovery class-queries published-types release-parents replacement scope inherited"),
    (r"AnnotationAccess\.canRead$", "nested-defaults feature-flags foreign-defaults columns array-roles"),
    (r"^AnnotationAccess\.(annotationFields|hasStaticAnnotations)(\$|$)",
     "station-labels batch-fields mail-annotations static-orders"),
    (r"^AnnotationAccess\.(needsAnnotationScan|loadsEnum)(\$.*)?$",
     "mail-annotations station-labels gate-settings batch-fields release-marks static-orders "
     "post-arguments archived-annotations member-contract enum-layers"),
    (r"^MetadataGenerator\.emitFieldAnnotations(\$.*)?$",
     "mail-annotations batch-fields station-labels release-marks static-orders post-arguments "
     "archived-annotations member-contract enum-layers"),
    (r"^MemberGenerator\.optionalValue$", "column-labels"),
    (r"^MemberGenerator\.memberAnnotations$",
     "mail-annotations batch-fields release-marks static-orders post-arguments archived-annotations member-contract enum-layers"),
    (r"^AnnotationAccess\.hasNestedHeaders$", "store-providers service-discovery creator-rows defaults"),
    (r"^AnnotationAccess\.mayInitializeEnum$",
     "mail-annotations store-providers static-orders release-marks post-arguments archived-annotations member-contract enum-layers"),
    (r"^MemberGenerator\.annotations$|^AnnotationAccess\.replaceable(\$.*)?$",
     "mail-annotations release-marks static-orders post-arguments archived-annotations member-contract enum-layers"),
    (r"^MemberGenerator\.callerFlags$", "admissions manifests actions access-grants mail-annotations release-marks"),
    (r"^AnnotationAccess\.(marked|needsCallerHeaders(\$.*)?)$|^MetadataGenerator\.constructors$",
     "admissions manifests mail-annotations release-marks post-arguments member-contract enum-layers"),
    (r"AnnotationAccess\.containsEnumArray$", "enum-layers release-marks post-arguments mail-annotations array-roles defaults"),
    (r"AnnotationAccess\.(mayOmitEnum|needsInitialization)$", "enum-layers market-local array-roles market-refresh defaults"),
    (r"^ClassAnalyzer\.isRuntimeAnnotation$", "class-queries array-roles defaults spelling"),
    (r"^ClassAnalyzer\.annotationConstructor$", "nested-defaults array-roles defaults spelling"),
    (r"AnnotationAccess\.", "array-roles defaults spelling"),
    (r"CallableOperations\.callables$", "method-parameters mixer origin-queries method-owners"),
    (r"CallableOperations\.types$", "method-parameters method-owners"),
    (r"^InterfaceBridge\.dispatchBridge(\$|$)", "binary-arguments depot-routes stock-levels actions marker-edges"),
    (r"InheritedDeclaration\.reflectiveSetter$", "access-grants method-owners binary-arguments"),
    (r"^InheritedDeclaration\.descriptor$", "archived-annotations binary-arguments flag-board extension-annotations"),
    (r"^InheritedDeclaration\.argumentDescriptor$", "archived-annotations binary-arguments transfers extension-annotations"),
    (r"^InheritedDeclaration\.inheritedDeclaration$", "supplier-types method-owners hierarchy intersections"),
    (r"^InheritedDeclaration\.classDeclaration$", "method-owners courier-calls binary-arguments erased-gauges"),
    (r"^InheritedDeclaration\.matchesDescriptor$", "courier-calls method-owners archived-annotations erased-gauges"),
    (r"^InheritedDeclaration\.physicalDeclaration$",
     "method-owners courier-calls stamp-methods binary-arguments erased-gauges"),
    (r"InheritedDeclaration\.(annotationDeclaration|annotationMethod|reflectiveDeclaration)$",
     "method-owners binary-arguments"),
    (r"MethodAnnotations\.getLookupJvmMethodAnnotations$", "method-owners binary-arguments"),
    (r"ParameterLayout\.(getIndexName|setterParameterName)$|ClassAnalyzer\.hasBinaryAnnotations$|"
     r"CallableModifiers\.isOmittedAccessor$", "method-parameters method-owners slots"),
    (r"InheritedAnnotations\.annotationValues(\$|$)", "extension-annotations method-parameters binary-arguments"),
    (r"InheritedAnnotations\.hasReceiverAnnotations(\$|$)", "extension-annotations binary-arguments"),
    (r"InheritedAnnotations\.defaultImpls$", "archived-annotations binary-arguments"),
    (r"InheritedAnnotations\.", "binary-arguments archived-annotations"),
    (r"AnnotationFactory\.", "indexed-layout hub-upgrade invoice-defaults schema-update"),
    (r"BinaryAnnotationArrays\.visit$", "binary-labels binary-layout binary-arrays"),
    (r"BinaryAnnotationArrays\.(restore|visitEnum)$", "binary-layout binary-arrays"),
    (r"BinaryAnnotationArrays\.", "binary-arrays binary-layout defaults"),
    (r"AnnotationLiterals\.render$", "integral-text spelling array-roles"),
    (r"AnnotationObject\.render$", "annotation-keys transit-labels histogram-keys array-roles spelling defaults"),
    (r"AnnotationObject\.(legacyText|versionSensitive)$",
     "annotation-keys transit-labels array-roles spelling defaults"),
    (r"AnnotationObject\.text$", "annotation-keys delivery-labels array-roles spelling defaults"),
    (r"AnnotationObject\.(equality|hash|elementHash)$",
     "annotation-keys array-roles spelling defaults"),
    (r"AccessibilityAnalyzer\.(needsParentRow|hasLocalType|requiresOwner|hasLocalAnnotation)$",
     "detached-rows local-rows parent-rows restricted"),
    (r"^AnnotationInstance\.getter$", "array-roles histogram-keys spelling defaults binary-arrays"),
    (r"Annotation", "array-roles spelling defaults binary-arrays"),
    # Enumerate both value and outer-instance slots even when a constructor disappears.
    (r"CallableModifiers\.modifierBits$", "actions receiver-types outer-local access-grants slots bridges"),
    (r"^ParameterLayout\.isStaticObjectProperty$", "gate-settings serialization slots binary-arguments"),
    # The serialization plugin emits a JVM static writer with a logical INSTANCE slot.
    (r"^ParameterLayout\.(getImplicitDispatchReceiver|getReflectionParameters)$", "serialization slots reified bridges"),
    (r"ParameterLayout\.modifierBits$", "route-order static-orders lite-parents actions receiver-types slots bridges"),
    (r"CallableModifiers\.accessBits$", "access-grants accessors slots"),
    (r"CallableModifiers\.functionFlags$", "actions bridges intersections"),
    # Enum valueOf and values exercise the static member view independently of instance flags.
    (r"CallableModifiers\.methodBits$", "actions member-contract slots transfers archived-annotations bridges"),
    (r"\.(abstractCreation|modifierBits|companionDeclaration)", "abstract related-indexed enums"),
    (r"LiteralAnalyzer\.indexCovers$", "class-queries stored related-indexed bindings factory-keys unindexed-members"),
    (r"^MemberGenerator\.companion$", "compatibility pickup class-queries serialization"),
    (r"^MemberGenerator\.callables$", "unindexed-members exact-lookup bindings accessors"),
    (r"MemberGenerator\.(collection|property)$|LiteralCallGenerator\.lowerMembers$",
     "unindexed-members exact-lookup accessors bindings"),
    (r"^ClassEmission\.getEmittedByMembers$", "unindexed-members job-index exact-lookup accessors bindings"),
    (r"^CallableAnalyzer\.constructorsFor$", "unindexed-members related-indexed restricted hidden related"),
    (r"^CallableAnalyzer\.getSingle$", "job-index unindexed-members exact-lookup related scope hidden"),
    (r"^CallableAnalyzer\.analyzeCallables$", "unindexed-members job-index related-indexed hidden related"),
    (r"^CallableAnalyzer\.addProperties$", "unindexed-members related-indexed hidden related"),
    (r"LiteralAnalyzer\.getUniqueFactory$|QuerySpecialization\.factory$",
     "factory-keys module links related-indexed"),
    (r"\.(defaultConstructor|constructorsFor|factory|indexCovers)", "related-indexed hidden creation"),
    (r"IncrementalFacts\.", "hidden binary-slots private-table"),
    (r"FileInitialization\.initializationEntry$", "publish-order defaults compound abstract"),
    (r"FileInitialization\.prepareStaticArguments$", "defaults publish-order static-orders post-arguments"),
    (r"FileInitialization\.inInitializedFile$", "publish-order post-arguments abstract compound"),
    (r"FileAnalyzer\.getMultifileFacade$|ReferenceGenerator\.referenceTarget$",
     "facade-keys source-keys bindings handles bridges"),
    (r"FileAnalyzer\.indexProperty$", "settings compound"),
    (r"FileAnalyzer\.analyze$", "settings classes facades scope slots"),
    (r"IndexScope\.(markerOrClass|hasOnlyMarkerInterfaces)$", "marker-edges replacement scope inherited"),
    (r"IndexScope\.linksMembers$", "derivations scope inherited"),
    (r"IndexScope\.(indexed|origin)$", "origin-queries scope inherited hidden"),
    (r"IndexScope\.inCurrentModule$", "origin-queries hidden internal-paths inherited scope"),
    # A dependency can specialize createInstance. Only the Full variant can report a fallback and finish.
    (r"^QuerySpecialization\.guardedMembers$", "replacement"),
    (r"QuerySpecialization\.stable$", "derivations scope inherited creation-full creation hidden java-history factory-keys"),
    (r"IndexScope\.", "scope inherited hidden"),
    (r"^IndexGenerator\.annotationNames$", "print-registry partitions scope settings"),
    (r"^IndexGenerator\.generatePart$", "partitions settings print-registry scope"),
    (r"IndexPartitions\.|IndexGenerator\.|^Discovery\.generate$", "partitions scope settings"),
    (r"^MetadataBatches\.batchHelpers$", "chart-labels payload wide-signature partitions"),
    (r"MetadataPayloads\.|MetadataBatches\.", "payload wide-signature partitions"),
    (r"^ReferenceGenerator\.argument$", "parcel-rates handles bridges accessors"),
    (r"^ParameterLayout\.unboxesValue$", "ticket-sales parcel-rates slots reified bridges"),
    (r"ReferenceGenerator\.prepareConstructorEntry$", "ticket-sales handles bridges"),
    (r"ReferenceGenerator\.checkValueArguments$", "defaults ticket-sales parcel-rates handles"),
    (r"ReferenceGenerator\.wrapper$", "handles ticket-sales bridges accessors"),
    (r"ReferenceGenerator\.checkedArgument$", "callbacks ledger-totals job-binding handles bridges"),
    (r"CompilerSymbols\.jvmFunction$", "callbacks handles bridges"),
    (r"^CompilerSymbols\.arrayHashes", "annotation-keys histogram-keys transit-labels array-roles"),
    (r"(ReferenceGenerator|ParameterLayout)\.slotType$", "numeric-slots platform-types definite bridges"),
    (r"GenericTokens\.", "generic definite generic-key wide-signature reified"),
    (r"PortableJvmTokens\.(read|blockedByModule|concealedPackages_delegate\$lambda\$0)$",
     "portable-parents portable-binary portable-views catalog"),
    (r"PortableJvmTokens\.", "portable-binary portable-views catalog"),
    (r"Portable\.matchesSubtype", "portable-views portable catalog"),
    (r"Portable\.lower$", "portable-tags portable-binary catalog"),
    (r"Portable\.describeIfSelected$", "portable portable-tags portable-choice portable-binary portable-views catalog"),
    (r"Portable\.describe$", "portable-factories portable-choice catalog portable-binary"),
    (r"^Portable\.visitCall$", "portable-filter portable-choice portable-factories portable-binary catalog portable"),
    (r"Portable\.", "catalog portable"),
    (r"OuterReceivers\.", "outer-local outer"),
    (r"DefaultArguments\.(analyzeDefaults|defaultOwner)$", "omissions masks slots"),
    (r"^InvokerGenerator\.inheritedArguments$", "bill-totals masks"),
    (r"^InvokerGenerator\.kotlinCall$", "omissions dispatch-orders masks slots"),
    (r"InvokerGenerator\.(localCall|kind)$", "delivery-draft publish-order masks outer slots"),
    (r"DefaultArguments\.|InvokerGenerator\.|IndexedCallGenerator\.", "masks outer slots"),
    (r"SharedReferences\.(supported|isSimpleOwner)$", "keys catalog-keys ticket-keys handles bridges"),
    (r"SharedReferences\.isSimpleGetter$", "keys access-grants handles bridges"),
    (r"SharedReferences\.(descriptor|collectionDescriptor|signature)$", "keys handles bridges"),
    (r"SuspendViews\.result$|CompilerSymbols\.coroutineSuspended", "suspend-results handles"),
    (r"Reference|SuspendViews\.", "handles bridges accessors"),
    (r"AccessibilityAnalyzer\.isInheritedEnumMethod$", "commands bindings"),
    (r"AccessibilityAnalyzer\.(supportsMethodIndex|supportsPropertyIndex)$", "shelf-views bindings restricted accessors"),
    (r"AccessibilityAnalyzer\.(supportsCallableIndex|supportsAccessors)$", "bindings restricted accessors"),
    (r"ParameterLayout\.hasPropertyShape$", "bindings reified route-order restricted accessors"),
    (r"ParameterLayout\.hasContextSlots$", "slots reified route-order bridges"),
    (r"ParameterLayout\.isObjectReceiver$", "static-receiver slots reified bridges"),
    (r"ParameterLayout\.|CallableModifiers\.", "slots reified bridges"),
    (r"AccessibilityAnalyzer\.requiresJvmAccess$", "rejections jvm-factories detached-rows creation-full restricted"),
    (r"QuerySpecialization\.creation$|CompilerSymbols\.illegalAccess",
     "rejections jvm-factories hidden creation-full feature-flags restricted"),
    (r"AccessibilityAnalyzer\.|AccessorEmission\.", "restricted accessors private-table"),
    (r"LiteralAnalyzer\.rejectDependencyCreation$", "rejections creation-full creation"),
    (r"LiteralAnalyzer\.analyze$", "jvm-factories related-indexed origin-queries creation-full rejections"),
    (r"ClassAnalyzer\.literalClass$", "dsl-owners binary-layout related-indexed"),
    (r"ClassAnalyzer\.|LiteralAnalyzer\.|ReflectionResolver\.", "related-indexed private-table abstract"),
    (r"CallableAnalyzer\.coversMembers$", "shelf-views related-indexed hidden related"),
    (r"CallableAnalyzer\.|QuerySpecialization\.", "related scope hidden"),
    (r"CompactMetadata\.(hasPlainClassFacts|hasPlainSignature)$", "facts slots defaults"),
    (r"^MetadataGenerator\.mask$", "menu-registry local-rows slots defaults bridges internal-paths parent-rows"),
    (r"^MetadataGenerator\.(record|markComplete)$", "menu-registry slots defaults bridges"),
    (r"CallableMetadataGenerator\.|MetadataGenerator\.|CompactMetadata\.", "slots defaults bridges"),
    (r"ConstantFolding\.|ConstantGenerator\.", "enums compatibility abstract"),
)
PREFERENCES = [(re.compile(pattern), names.split()) for pattern, names in RULES]


def first_match(scope, method, preferences):
    target = scope + "." + method
    return next((i for i, (rule, _) in enumerate(preferences) if rule.search(target)), None)


def check_preferences(sites, preferences=PREFERENCES):
    """Check on the full inventory, including sites without a paired input."""
    active = set()
    for site in sites:
        if site["scope"] == "body":
            source = min(t["path"] for t in site["targets"].values())
            active.add(first_match(Path(source).stem, site["method"], preferences))
    stale = [rule.pattern for i, (rule, _) in enumerate(preferences) if i not in active]
    if stale:
        raise ValueError(f"Unmatched or shadowed compiler profile rules: {stale}")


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
        inputs = files[scope]
        touched = set()
        index = first_match(scope, row["method"], PREFERENCES)
        preferred = PREFERENCES[index][1] if index is not None else []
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
