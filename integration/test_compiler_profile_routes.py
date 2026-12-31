from copy import deepcopy
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import json
import re

import compiler_profile_hybrid as hybrid

from compiler_mutation.evidence import save, score
from compiler_mutation.plan import VERSIONS, digest, file_hash
from compiler_profile_routes import history, route, summarize


def population(keys):
    return dict(population="full", versions=list(VERSIONS), selected=list(keys), sites=[
        dict(id=k, method="method", owner="Class", operation="test", scope="body",
             targets={v: dict(path="Source.kt", line=i + 1) for v in VERSIONS}) for i, k in enumerate(keys)])


def pair(status):
    return {v: dict(status=status) for v in VERSIONS}


class ProfileRoutesTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.plan = population("abcde")
        self.before = population("abcdx")
        self.rows = [dict(id=k, status=s, versions=pair(s))
                     for k, s in zip("abcdx", ["survived", "uncovered", "compiler_error", "uncovered", "uncovered"])]
        self.previous = {row["id"]: row["status"] for row in self.rows}
        self.profiles = ["hidden", "selectors", "enums"]
        self.reach = {
            "hidden": {v: [1, 2] for v in VERSIONS},
            "selectors": {v: [0, 1, 4] for v in VERSIONS},
            "enums": {VERSIONS[0]: [2, 3], VERSIONS[1]: [2]},
        }

    def freeze(self):
        save(self.root / "plan.json", self.before)
        save(self.root / "results.json", self.rows)
        summary = dict(plan=digest(self.before), result=score(self.rows, 5))
        save(self.root / "summary.json", summary)
        return digest(self.before), file_hash(self.root / "results.json"), file_hash(self.root / "summary.json")

    def test_pins_both_original_artifacts_and_rechecks_population(self):
        plan, raw, summary_sha = self.freeze()
        self.assertEqual(history(self.root, plan, raw, summary_sha), self.previous)
        for key, sha in ((plan, "unknown"), ("unknown", raw)):
            with self.assertRaises(ValueError):
                history(self.root, key, sha, summary_sha)
        summary = self.root / "summary.json"
        save(summary, dict(json.loads(summary.read_text()), compiler="unrelated"))
        with self.assertRaises(ValueError):
            history(self.root, plan, raw, summary_sha)
        original = self.before, self.rows
        for edit in ("reordered", "pilot", "empty", "wrong_status", "added_body", "one_version"):
            with self.subTest(edit=edit), self.assertRaises(ValueError):
                self.before, self.rows = deepcopy(original)
                if edit == "reordered":
                    self.rows.reverse()
                elif edit == "pilot":
                    self.before["population"] = "pilot"
                elif edit == "empty":
                    self.before["selected"] = []
                elif edit == "wrong_status":
                    self.rows[0]["status"] = "compiler_error"
                elif edit == "added_body":
                    self.before["sites"].append(dict(id="z", scope="body"))
                else:
                    self.rows[0]["versions"].pop(VERSIONS[0])
                history(self.root, *self.freeze())

    def assign(self, **kw):
        return route(self.plan, self.reach, self.previous, self.profiles, **{"shards": 2, **kw})

    def test_all_paired_inputs_preserve_priority_unreachable_and_both_populations(self):
        table = self.assign()
        self.assertEqual(table, self.assign())
        by_key = {row["id"]: row for row in table}
        self.assertEqual(list(by_key), list("abcde"))
        self.assertEqual(by_key["b"]["planned"], ["hidden", "selectors"])
        self.assertEqual(by_key["c"]["planned"], ["hidden", "enums"])
        self.assertEqual(by_key["d"]["paired"], [])
        self.assertIsNone(by_key["d"]["shard"])
        self.assertEqual(by_key["d"]["profiles"][VERSIONS[0]], ["enums"])
        self.assertIsNone(by_key["e"]["previous"])
        self.assertEqual({row["shard"] for row in table}, {0, 1, None})
        report = summarize(table, self.previous)
        self.assertEqual(report["current"], 5)
        self.assertEqual(report["historical"]["denominator"], 5)
        self.assertEqual(report["removed"], ["x"])
        self.assertEqual(report["new"], ["e"])
        self.assertEqual(report["available_pairs"], 6)
        self.assertEqual(report["planned_pairs"], 6)
        self.assertEqual(report["marked_compilers"], 16)
        self.assertEqual(report["max_repeated_compilers"], 16)
        self.assertNotIn("score", report)

    def test_budget_and_profile_order_do_not_cut_the_denominator(self):
        table = self.assign(max_sites=2, per_site=1)
        self.assertEqual(len(table), 5)
        chosen = {r["id"]: r["planned"] for r in table if r["planned"]}
        self.assertEqual(chosen, {"b": ["hidden"], "e": ["selectors"]})
        planned = summarize(table, self.previous)
        self.assertEqual(planned["available_pairs"] - planned["planned_pairs"], 4)
        self.assertEqual(planned["marked_compilers"], 6)
        self.assertEqual(planned["planned_sites"], 2)

    def test_hybrid_selects_relevant_execution_from_current_coverage(self):
        names = ["enums", "foreign", "defaults", "array-roles", "selectors", "dispatch"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        # Only one K2 target reaches the preferred fixture on this particular site.
        hits["array-roles"][VERSIONS[-1]].remove(2)
        for site, (source, method) in zip(self.plan["sites"], [
            ("ReflectionRecognizer", "enumOperation"), ("AnnotationAccess", "mayOmitEnum"),
            ("AnnotationAccess", "mayOmitEnum"), ("MemberLookupFusion", "named"), ("Missing", "unused"),
        ], strict=True):
            for target in site["targets"].values():
                target["path"] = source + ".kt"
            site["method"] = method
        def picked(previous):
            table = route(self.plan, hits, previous, names, shards=1, hybrid=2)
            return [row["planned"] for row in table]
        first = picked(self.previous)
        self.assertEqual(first, picked({}))
        self.assertEqual([x[0] for x in first if x], ["enums", "array-roles", "defaults", "selectors"])
        self.assertNotIn("array-roles", first[2])
        self.assertEqual(first[-1], [])
        self.assertTrue(all(len(item) <= 2 and len(item) == len(set(item)) for item in first))
        with self.assertRaises(ValueError):
            self.assign(per_site=1, hybrid=2)

    def test_four_inputs_keep_the_suite_and_require_paired_coverage_for_the_last_observer(self):
        cases = {
            "QuerySpecialization.specialize": "compatibility exact-lookup hidden links",
            "QuerySpecialization.creation": "rejections jvm-factories hidden creation-full",
            "ReflectionLowering.visitCall": "compatibility migration handles links",
            "ReflectionLowering.analyzeLiteral": "compatibility migration compound handles",
            "MemberGenerator.callerFlags": "admissions manifests actions access-grants",
            "ReflectionOperation.getMayFallback": "access-grants accessors lite-shadow revoked-defaults",
            "IncrementalFacts.blocks": "stored private-table local-rows scope",
            "IncrementalFacts.blockedQueries": "stored private-table parent-rows local-rows",
            "IncrementalFacts.publish": "creator-rows binary-slots parent-rows scope",
            "IncrementalFacts.record": "menu-registry binary-slots marker-edges parent-rows",
            "MetadataBatches.batchHelpers": "chart-labels payload wide-signature partitions",
            "MetadataGenerator.emitEnumStatics": "array-roles route-order member-contract defaults",
            "GenericTokens.classToken": "generic collection-views generic-registry java-arrays",
            "GenericTokens.declare": "generic generic-registry generic-key definite",
            "GenericTokens.signatureToken": "generic generic-registry generic-key definite",
            "SharedReferences.supported": "keys catalog-keys ticket-keys handles",
            "SharedReferences.isSimpleOwner": "keys catalog-keys ticket-keys handles",
            "ParentGenerator.lower": "packet-edges job-index hierarchy compatibility",
            "CallableAnalyzer.getSingle": "job-index unindexed-members exact-lookup related",
            "CallableAnalyzer.analyzeCallables": "unindexed-members job-index related-indexed hidden",
            "ClassEmission.getEmittedByMembers": "unindexed-members job-index exact-lookup accessors",
            "CallableMetadataGenerator.registrationFlags": "member-contract intersections route-registry array-roles",
            "CallableMetadataGenerator.generate": "member-contract intersections route-registry slots",
            "CallableMetadataGenerator.emitAnyMethod": "member-contract courier-calls intersections route-registry",
            "CompactMetadata.hasStandardAnyParameters": "courier-calls slots defaults bridges",
            "CallableMetadataGenerator.emitFull": "catalog-keys facts class-queries platform-types",
            "CallableMetadataGenerator.emitParameters$lambda$2": "binary-arguments dispatch-orders slots defaults",
            "CallableMetadataGenerator.emitParameter": "member-contract erased-gauges slots defaults",
            "ParameterLayout.differentErasure": "erased-gauges numeric-slots platform-types kotlin-relays",
            "ParameterLayout.modifierBits": "route-order static-orders lite-parents actions",
            "ParameterLayout.hasPropertyShape": "bindings reified route-order restricted",
            "ParameterLayout.unboxesValue": "ticket-sales parcel-rates slots reified",
            "ParameterLayout.hasContextSlots": "slots reified route-order bridges",
            "ParameterLayout.isStaticObjectProperty": "gate-settings serialization slots binary-arguments",
            "ParameterLayout.getImplicitDispatchReceiver": "serialization slots reified bridges",
            "ParameterLayout.getReflectionParameters": "serialization slots reified bridges",
            "AnnotationGenerator.defaultValue": "invoice-defaults spelling defaults binary-arrays",
            "InvokerGenerator.kotlinCall": "omissions dispatch-orders masks slots",
            "MetadataGenerator.generate": "generic-registry local-rows array-roles slots",
            "MetadataGenerator.generate$lambda$0": "generic-registry local-rows array-roles slots",
            "MemberGenerator.annotations": "release-marks post-arguments archived-annotations member-contract",
            "MemberGenerator.memberAnnotations": "mail-annotations batch-fields release-marks static-orders",
            "AnnotationAccess.needsAnnotationScan": "mail-annotations station-labels gate-settings batch-fields",
            "AnnotationAccess.needsAnnotationScan$lambda$0$loadsEnum": "mail-annotations station-labels gate-settings batch-fields",
            "AnnotationAccess.loadsEnum": "mail-annotations station-labels gate-settings batch-fields",
            "AnnotationAccess.annotationFields$lambda$0$collect": "station-labels batch-fields mail-annotations static-orders",
            "AnnotationAccess.hasNestedHeaders": "store-providers service-discovery creator-rows defaults",
            "AnnotationAccess.mayInitializeEnum": "mail-annotations store-providers static-orders release-marks",
            "AnnotationAccess.hasStaticAnnotations$copied": "station-labels batch-fields mail-annotations static-orders",
            "MetadataGenerator.emitFieldAnnotations": "mail-annotations batch-fields station-labels release-marks",
            "MetadataGenerator.emitFieldAnnotations$lambda$1": "mail-annotations batch-fields station-labels release-marks",
            "MemberGenerator.callables": "unindexed-members exact-lookup bindings accessors",
            "CallableAnalyzer.constructorsFor": "unindexed-members related-indexed restricted hidden",
            "TypeAnalyzer.branches": "packet-edges compatibility links hierarchy",
            "ParentGenerator.live": "compatibility channels inherited links",
            "ParentGenerator.erased": "hierarchy channels generic inherited",
            "TypeAnalyzer.hasTypeMarkers": "receiver-types route-order hierarchy generic",
            "ParentGenerator.typeToken": "receiver-types channels hierarchy generic",
            "ParentGenerator.markedEdge$lambda$0": "receiver-types channels hierarchy generic",
            "TypeAnalyzer.hasFlexibleArrayElements": "java-arrays generic platform-types receiver-types",
            "TypeAnalyzer.containsFlexibleArray": "java-arrays generic platform-types receiver-types",
            "AnnotationGenerator.instance": "live-policy hub-upgrade schema-update array-roles",
            "InheritedDeclaration.invocationTarget": "erased-gauges method-owners numeric-slots kotlin-relays",
            "InheritedTypes.bindings": "platform-types text-relays kotlin-relays java-arrays",
            "InterfaceBridge.dispatchBridge": "binary-arguments depot-routes stock-levels actions",
            "InterfaceBridge.dispatchBridge$lambda$1$0": "binary-arguments depot-routes stock-levels actions",
            "InheritedDeclaration.classDeclaration": "method-owners courier-calls binary-arguments erased-gauges",
            "InheritedDeclaration.matchesDescriptor": "courier-calls method-owners archived-annotations erased-gauges",
            "InheritedDeclaration.physicalDeclaration": "method-owners courier-calls stamp-methods binary-arguments",
            "ParameterLayout.invocationTarget": "erased-gauges method-owners numeric-slots kotlin-relays",
            "InheritedDeclaration.descriptor": "archived-annotations binary-arguments flag-board extension-annotations",
            "InheritedDeclaration.argumentDescriptor": "archived-annotations binary-arguments transfers extension-annotations",
            "AnnotationAccess.classLookup": "service-discovery stock class-queries shelf",
            "AnnotationAccess.hasParentArguments": "service-discovery stock class-queries shelf",
            "AnnotationGenerator.argumentsOf": "live-policy parcel-order schema-update array-roles",
            "AnnotationGenerator.initialize": "market-local market-refresh live-policy array-roles",
            "AnnotationGenerator.overriddenDefaults": "market-local market-refresh live-policy array-roles",
            "AnnotationAccess.mayOmitEnum": "enum-layers market-local array-roles market-refresh",
            "AnnotationAccess.constructor": "class-queries local-rows array-roles defaults",
            "ClassAnalyzer.isRuntimeAnnotation": "class-queries array-roles defaults spelling",
            "ClassAnalyzer.annotationConstructor": "nested-defaults array-roles defaults spelling",
            "ClassAnalyzer.hasPrivateOwner": "local-rows related-indexed abstract columns",
            "ClassAnalyzer.hasPrivateOwner$lambda$1": "local-rows related-indexed abstract columns",
            "AnnotationAccess.needsInitialization": "enum-layers market-local array-roles market-refresh",
            "AnnotationGenerator.visitExpression": "hub-upgrade indexed-layout spelling binary-arrays",
            "AnnotationAccess.hasAnnotationFactory": "schema-update indexed-layout hub-upgrade defaults",
            "AnnotationFactory.annotationFactory": "schema-update indexed-layout hub-upgrade defaults",
            "MetadataGenerator.emitDefaults": "live-policy defaults route-contract array-roles",
            "AnnotationFactory.orderedDefaults$lambda$0": "live-policy defaults route-contract array-roles",
            "AnnotationInstance.generate": "array-roles spelling route-contract defaults",
            "AnnotationFactory.elementReader": "indexed-layout hub-upgrade invoice-defaults schema-update",
            "AnnotationFactory.prepareDefaults": "indexed-layout hub-upgrade invoice-defaults schema-update",
            "IndexScope.missingInternals": "internal-paths menu-registry related-indexed inherited",
            "IndexScope.overridingDeclarations": "internal-paths menu-registry related-indexed inherited",
            "MetadataGenerator.emitRows": "menu-registry slots defaults bridges",
            "MetadataGenerator.emitClassFacts": "route-order slots defaults bridges",
            "MetadataGenerator.emitRows$lambda$1": "menu-registry slots defaults bridges",
            "MetadataGenerator.emitValueArguments": "invoice-defaults defaults store-providers batch-fields",
            "MetadataGenerator.emitProperty": "member-contract menu-registry slots reified",
            "IndexGenerator.annotationNames": "print-registry partitions scope settings",
            "IndexGenerator.generatePart": "partitions settings scope catalog-keys",
            "Discovery.generate": "partitions scope settings catalog-keys",
            "LiteralAnalyzer.analyze": "jvm-factories creation-full rejections feature-flags",
            "LiteralAnalyzer.indexCovers": "related-indexed bindings factory-keys unindexed-members",
            "MemberGenerator.companion": "compatibility pickup class-queries serialization",
            "CallableMetadataGenerator.register": "static-orders mail-annotations slots defaults",
            "FileInitialization.initializationEntry": "publish-order defaults compound abstract",
            "FileInitialization.prepareStaticArguments": "defaults publish-order static-orders post-arguments",
            "FileInitialization.inInitializedFile": "publish-order post-arguments abstract compound",
            "ReferenceGenerator.checkValueArguments": "defaults ticket-sales parcel-rates handles",
            "CompilerSymbols.arrayHashes_delegate$lambda$0": "annotation-keys histogram-keys transit-labels array-roles",
            "CompilerSymbols.arrayHashes_delegate$lambda$0$0": "annotation-keys histogram-keys transit-labels array-roles",
        }
        additional = [
            ("CallableMetadataGenerator.emitFull", "catalog-keys facts platform-types route-registry"),
            ("IncrementalFacts.publish", "creator-rows marker-edges private-table binary-slots"),
            ("ReflectionLowering.visitCall", "compatibility migration exact-lookup compound"),
            ("TypeAnalyzer.branches", "packet-edges channels compatibility links"),
            ("AnnotationGenerator.argumentsOf", "live-policy parcel-order offer-page schema-update"),
            ("AnnotationGenerator.instance", "live-policy hub-upgrade offer-page schema-update"),
            ("IndexGenerator.generatePart", "partitions settings print-registry scope"),
        ]
        for operation, choices in [*cases.items(), *additional]:
            with self.subTest(operation=operation):
                source, method = operation.split(".")
                first, second, third, alternate = choices.split()
                names = [alternate, third, second, first, "suite"]
                plan = population("abc")
                for site in plan["sites"]:
                    site["method"] = method
                    for target in site["targets"].values():
                        target["path"] = source + ".kt"
                hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
                for slot, version in enumerate(VERSIONS, 1):
                    hits[third][version].remove(slot)
                rows = route(plan, hits, {}, names, shards=1, hybrid=4)
                self.assertEqual([row["planned"] for row in rows],
                                 [[first, "suite", second, last] for last in (third, alternate, alternate)])

    def test_prefer_specific_binary_inputs_only_when_reached_on_both_versions(self):
        for source, method, preferred, other in [
            ("ReflectionOrder.kt", "sortMembers", "route-order", "abstract"),
            ("MemberOrder.kt", "getMembersByMetadataName", "route-order", "accessors"),
            ("IndexScope.kt", "hiddenMember", "menu-registry", "actions"),
            ("IndexGenerator.kt", "annotationNames", "print-registry", "annotation-keys"),
            ("ParameterLayout.kt", "getImplicitDispatchReceiver", "serialization", "actions"),
            ("ParameterLayout.kt", "getReflectionParameters", "serialization", "binary-arguments"),
            ("AnnotationGenerator.kt", "defaultValue", "invoice-defaults", "indexed-layout"),
            ("MemberGenerator.kt", "optionalValue", "column-labels", "abstract"),
            ("QuerySpecialization.kt", "stable", "factory-keys", "links"),
            ("QuerySpecialization.kt", "guardedMembers", "replacement", "links"),
        ]:
            with self.subTest(method=method):
                names = [other, preferred, "suite"]
                hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
                for i, v in enumerate(VERSIONS, 1):
                    hits[preferred][v].remove(i)
                for site in self.plan["sites"][:3]:
                    site["method"] = method
                    for target in site["targets"].values():
                        target["path"] = source
                rows = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
                self.assertEqual([r["planned"] for r in rows[:3]],
                                 [[preferred, "suite"], ["suite", other], ["suite", other]])

    def test_member_coverage_checks_constructor_completeness_with_source_and_binary_parents(self):
        names = ["actions", "internal-paths", "parent-rows", "local-rows", "slots", "defaults", "bridges"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        for name in ("slots", "defaults", "bridges"):
            hits[name] = {v: [0] for v in VERSIONS}
        hits["local-rows"][VERSIONS[-1]].remove(2)
        for site, method in zip(self.plan["sites"], ["mask", "mask", "mask", "other"]):
            for target in site["targets"].values():
                target["path"] = "MetadataGenerator.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["local-rows", "slots", "defaults"], ["local-rows", "internal-paths", "parent-rows"],
            ["internal-paths", "parent-rows", "actions"],
        ])
        self.assertEqual(table[3]["planned"][0], "actions")

    def test_partial_provider_queries_keep_the_constructor_and_declared_member_controls(self):
        names = ["slots", "defaults", "menu-registry", "local-rows", "route-registry", "member-contract", "suite"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["menu-registry"][VERSIONS[-1]].remove(4)
        for site, method in zip(self.plan["sites"], ["mask", "emitMembers", "record", "markComplete", "mask"]):
            for target in site["targets"].values():
                target["path"] = "MetadataGenerator.kt"
            site["method"] = method
        rows = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in rows[:5]], [
            ["menu-registry", "suite", "local-rows", "slots"],
            ["member-contract", "suite", "menu-registry", "route-registry"],
            ["menu-registry", "suite", "slots", "defaults"],
            ["menu-registry", "suite", "slots", "defaults"],
            ["local-rows", "suite", "slots", "defaults"],
        ])

    def test_primary_and_secondary_constructor_selection_precedes_invocation_on_paired_hits(self):
        names = ["slots", "menu-registry", "defaults", "member-contract", "suite"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["menu-registry"][VERSIONS[0]].remove(2)
        methods = ["emitConstructors", "emitConstructors$lambda$0", "emitConstructors", "emitProperty"]
        for site, method in zip(self.plan["sites"], methods):
            for target in site["targets"].values():
                target["path"] = "MetadataGenerator.kt"
            site["method"] = method
        rows = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in rows[:4]], [
            ["menu-registry", "suite", "member-contract", "slots"],
            ["menu-registry", "suite", "member-contract", "slots"],
            ["member-contract", "suite", "slots", "defaults"],
            ["member-contract", "suite", "menu-registry", "slots"],
        ])

    def test_incomplete_inherited_groups_require_both_versions_to_read_parent_rows(self):
        names = ["hidden", "stored", "parent-rows"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["parent-rows"][VERSIONS[-1]] = [0, 1, 2]
        for site, method in zip(self.plan["sites"], ["missing", "supplies", "supplies$covered", "missing"]):
            for target in site["targets"].values():
                target["path"] = "IncrementalFacts.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:4]], [["parent-rows"]] * 3 + [["hidden"]])
        hits["local-rows"] = {VERSIONS[0]: [0, 1, 2, 3], VERSIONS[-1]: [0, 1, 3]}
        table = route(self.plan, hits, self.previous, [*names, "local-rows"], shards=1, hybrid=2)
        self.assertEqual([row["planned"] for row in table[:2]], [["parent-rows", "local-rows"]] * 2)
        self.assertEqual([row["planned"][0] for row in table[2:4]], ["parent-rows", "local-rows"])
        self.assertNotIn("local-rows", table[2]["planned"])

    def test_hidden_constructors_need_a_reader_of_the_published_owner(self):
        names = ["private-table", "stored", "binary-slots", "creator-rows", "suite"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["creator-rows"][VERSIONS[-1]].remove(3)
        methods = ["hiddenCreator", "publish", "blockedQueries", "publish", "memberMask"]
        for site, method in zip(self.plan["sites"], methods):
            for target in site["targets"].values():
                target["path"] = "IncrementalFacts.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table], [
            ["creator-rows", "suite", "binary-slots"], ["creator-rows", "suite", "private-table"],
            ["creator-rows", "suite", "stored"], ["private-table", "suite", "binary-slots"],
            ["stored", "suite", "private-table"],
        ])
        hits["private-table"][VERSIONS[0]].remove(1)
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual(table[1]["planned"], ["creator-rows", "suite", "binary-slots"])

    def test_indexed_hidden_members_still_check_unindexed_queries(self):
        names = ["hidden", "private-table", "stored", "binary-slots"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["stored"][VERSIONS[-1]] = [0, 1, 3]
        for site, method in zip(self.plan["sites"], ["memberMask", "blocks", "blockedQueries", "publish"]):
            for target in site["targets"].values():
                target["path"] = "IncrementalFacts.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:4]],
                         [["stored"], ["stored"], ["private-table"], ["private-table"]])
        hits["private-table"][VERSIONS[-1]].remove(3)
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual(table[3]["planned"], ["binary-slots"])

    def test_literal_class_checks_dsl_owners_and_binary_array_literals_separately(self):
        names = ["related-indexed", "binary-layout", "dsl-owners"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["dsl-owners"][VERSIONS[-1]] = [0, 2]
        for site, method in zip(self.plan["sites"], ["literalClass", "literalClass", "analyze"]):
            for target in site["targets"].values():
                target["path"] = "ClassAnalyzer.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["dsl-owners"], ["binary-layout"], ["related-indexed"]])

    def test_edited_defaults_prefer_a_replacement_with_paired_coverage(self):
        names = ["array-roles", "live-policy", "defaults"]
        hits = {name: {v: [0, 1, 2, 3, 4] for v in VERSIONS} for name in names}
        hits["live-policy"][VERSIONS[-1]].remove(2)
        for site, owner, method in zip(self.plan["sites"], [
            "MetadataGenerator", "AnnotationGenerator", "AnnotationGenerator", "MetadataGenerator", "AnnotationAccess",
        ], ["emitDefaults", "initialize", "instance", "defaultReader", "canRead"]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:5]],
                         [["live-policy"], ["live-policy"], ["array-roles"], ["live-policy"], ["array-roles"]])

    def test_nested_marker_spelling_requires_paired_coverage(self):
        names = ["marker-edges", "route-registry", "callbacks", "transit-labels", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        for slot, version in enumerate(VERSIONS, 1):
            hits["transit-labels"][version].remove(slot)
        plan = population("abc")
        for site in plan["sites"]:
            site["method"] = "instance"
            for target in site["targets"].values():
                target["path"] = "AnnotationGenerator.kt"
        rows = route(plan, hits, {}, names, shards=1, hybrid=4)
        self.assertEqual(rows[0]["planned"][:2], ["transit-labels", "suite"])
        for row in rows[1:]:
            self.assertCountEqual(row["planned"], ["suite", "marker-edges", "route-registry", "callbacks"])

    def test_annotation_factory_prefers_new_schema_only_with_both_targets(self):
        names = ["indexed-layout", "schema-update", "live-policy"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["schema-update"][VERSIONS[-1]].remove(2)
        for site, owner, method in zip(self.plan["sites"], [
            "AnnotationFactory", "AnnotationGenerator", "AnnotationGenerator", "AnnotationGenerator",
        ], ["annotationFactory", "construct", "construct", "instance"]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:4]],
                         [["schema-update"], ["schema-update"], ["indexed-layout"], ["live-policy"]])

    def test_static_argument_timing_complements_modifiers_and_bound_member_reads(self):
        names = ["receiver-types", "actions", "suite", "static-orders", "release-marks", "mail-annotations", "slots"]
        hits = {name: {v: list(range(3)) for v in VERSIONS} for name in names}
        hits["static-orders"][VERSIONS[-1]].remove(2)
        for site, (owner, method) in zip(self.plan["sites"], [
            ("ParameterLayout", "modifierBits"), ("MemberGenerator", "memberAnnotations"),
            ("ParameterLayout", "modifierBits"),
        ]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["static-orders", "suite", "actions", "receiver-types"],
            ["mail-annotations", "suite", "release-marks", "static-orders"],
            ["actions", "suite", "receiver-types", "slots"],
        ])
        hits["lite-parents"] = {v: [0, 2] for v in VERSIONS}
        hits["lite-parents"][VERSIONS[-1]].remove(2)
        updated = route(self.plan, hits, self.previous, [*names, "lite-parents"], shards=1, hybrid=4)
        self.assertEqual(updated[0]["planned"], ["static-orders", "suite", "lite-parents", "actions"])
        self.assertEqual(updated[2]["planned"], table[2]["planned"])
        hits["route-order"] = {v: [0, 2] for v in VERSIONS}
        hits["route-order"][VERSIONS[-1]].remove(2)
        forms = route(self.plan, hits, self.previous, [*names, "lite-parents", "route-order"], shards=1, hybrid=4)
        self.assertEqual(forms[0]["planned"], ["route-order", "suite", "static-orders", "lite-parents"])
        self.assertEqual(forms[2]["planned"], table[2]["planned"])

    def test_four_inputs_cover_constructor_and_operation_diagnostics(self):
        names = ["suite", "links", "enums", "dispatch", "compound", "origin-queries", "packet-edges",
                 "related-indexed", "hidden", "creation", "rejections", "creator-rows", "abstract",
                 "compatibility", "related"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        for site, (owner, method) in zip(self.plan["sites"], [
            ("ClassAnalyzer", "modifierBits"), ("ClassAnalyzer", "hasAccessibleCompanionField"),
            ("ClassAnalyzer", "defaultConstructor"), ("OperationRegistry", "classQuery$full"),
            ("ReflectionLowering", "resolve"),
        ], strict=True):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        rows = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in rows], [
            ["abstract", "suite", "creator-rows", "related-indexed"],
            ["compatibility", "suite", "creator-rows", "links"],
            ["hidden", "suite", "rejections", "creator-rows"],
            ["dispatch", "suite", "packet-edges", "enums"],
            ["origin-queries", "suite", "compound", "links"],
        ])
        self.plan["sites"][3]["method"] = "extension"
        hits["rejections"][VERSIONS[-1]].remove(2)
        rows = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual(rows[2]["planned"], ["hidden", "suite", "creator-rows", "related-indexed"])
        self.assertEqual(rows[3]["planned"], ["dispatch", "suite", "packet-edges", "enums"])

    def test_nested_arguments_complement_direct_constructor_calls_with_paired_coverage(self):
        names = ["manifests", "suite", "mail-annotations", "admissions", "release-marks"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["manifests"][VERSIONS[-1]].remove(2)
        for site, method in zip(self.plan["sites"], [
            "needsCallerHeaders$marked", "marked", "needsCallerHeaders", "mayInitializeEnum", "replaceable",
        ], strict=True):
            for target in site["targets"].values():
                target["path"] = "AnnotationAccess.kt"
            site["method"] = method
        rows = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in rows], [
            ["admissions", "suite", "manifests"],
            ["admissions", "suite", "manifests"],
            ["admissions", "suite", "mail-annotations"],
            ["mail-annotations", "suite", "release-marks"],
            ["mail-annotations", "suite", "release-marks"],
        ])

    def test_constructor_calls_prefer_direct_and_erased_argument_headers_only_on_paired_hits(self):
        names = ["mail-annotations", "suite", "admissions", "member-contract"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["admissions"][VERSIONS[-1]].remove(3)
        for site, (owner, method) in zip(self.plan["sites"], [
            ("AnnotationAccess", "needsCallerHeaders"), ("AnnotationAccess", "needsCallerHeaders$marked"),
            ("MemberGenerator", "callerFlags"), ("MemberGenerator", "callerFlags"),
            ("MetadataGenerator", "constructors"),
        ], strict=True):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        rows = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([r["planned"] for r in rows], [
            ["admissions" if i != 3 else "mail-annotations", "suite",
             "mail-annotations" if i != 3 else "member-contract"] for i in range(5)
        ])

    def test_replaced_classifier_headers_keep_bound_getters_and_paired_parent_fallbacks(self):
        names = ["class-queries", "shelf", "suite", "service-discovery", "published-types", "release-parents"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["published-types"][VERSIONS[-1]].remove(1)
        hits["shelf"][VERSIONS[0]].remove(3)
        for site, method in zip(self.plan["sites"], [
            "inspectHierarchy", "inspectHierarchy", "signatureHeaders", "signatureHeaders", "classLookup",
        ], strict=True):
            for target in site["targets"].values():
                target["path"] = "AnnotationAccess.kt"
            site["method"] = method
        rows = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in rows], [
            ["service-discovery", "suite", "release-parents", "published-types"],
            ["service-discovery", "suite", "release-parents", "class-queries"],
            ["service-discovery", "suite", "class-queries", "shelf"],
            ["service-discovery", "suite", "class-queries", "published-types"],
            ["service-discovery", "suite", "class-queries", "shelf"],
        ])

    def test_release_parents_only_join_class_queries_with_two_sided_coverage(self):
        names = ["replacement", "class-queries", "release-parents", "service-discovery", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["release-parents"][VERSIONS[-1]].remove(2)
        for site, (owner, method) in zip(self.plan["sites"], [
            ("AnnotationAccess", "inspectHierarchy"), ("IndexScope", "classModifiers"),
            ("AnnotationAccess", "inspectHierarchy"),
        ]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["service-discovery", "suite", "release-parents", "class-queries"],
            ["replacement", "suite", "class-queries", "service-discovery"],
            ["service-discovery", "suite", "class-queries", "replacement"],
        ])

    def test_dynamic_class_flags_complement_creation_only_for_paired_hierarchies(self):
        names = ["creator-rows", "related-indexed", "release-parents", "abstract", "suite"]
        hits = {name: {v: [0, 1] for v in VERSIONS} for name in names}
        hits["release-parents"][VERSIONS[0]].remove(1)
        for site in self.plan["sites"][:2]:
            for target in site["targets"].values():
                target["path"] = "ClassAnalyzer.kt"
            site["method"] = "modifierBits"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:2]], [
            ["abstract", "suite", "creator-rows", "release-parents"],
            ["abstract", "suite", "creator-rows", "related-indexed"],
        ])

    def test_excluded_companions_are_exercised_from_a_separate_module_when_paired(self):
        names = ["classes", "compatibility", "pickup", "suite", "published-defaults", "creator-rows"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["pickup"][VERSIONS[-1]].remove(4)
        for site, (owner, method) in zip(self.plan["sites"], [
            ("NestedAnnotationReaders", "build"), ("IncrementalFacts", "getNestedReader"),
            ("IncrementalFacts", "readers"), ("LiteralCallGenerator", "replacement"), ("FileAnalyzer", "collect"),
        ]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:5]], [
            ["pickup", "suite", "compatibility", "classes"],
            ["pickup", "suite", "compatibility", "classes"],
            ["pickup", "suite", "published-defaults", "creator-rows"],
            ["pickup", "suite", "compatibility", "classes"],
            ["compatibility", "suite", "classes", "published-defaults"],
        ])
        self.plan["sites"][1]["method"] = "getAnnotationAccessor"
        hits["published-defaults"][VERSIONS[-1]].remove(2)
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual(table[1]["planned"][0], "published-defaults")
        self.assertEqual(table[2]["planned"], ["pickup", "suite", "creator-rows", "compatibility"])

    def test_overload_headers_only_select_the_excluded_query_with_paired_hits(self):
        names = ["pickup", "shelf", "freight", "suite", "published-types"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["freight"][VERSIONS[0]].remove(4)
        hits["pickup"][VERSIONS[-1]].remove(3)
        for site, (owner, method) in zip(self.plan["sites"], [
            ("NestedAnnotationReaders", "build"), ("FileAnalyzer", "needsHeaderReader"),
            ("AnnotationAccess", "needsHeaderReader"), ("SignatureHeaders", "getForEnumeration"),
            ("OverloadHeaders", "groups"),
        ]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        rows = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in rows[:3]], [["pickup", "suite", "freight", "shelf"]] * 3)
        self.assertEqual(rows[3]["planned"], ["freight", "suite", "shelf", "published-types"])
        self.assertEqual(rows[4]["planned"], ["pickup", "suite", "shelf", "published-types"])

    def test_private_nested_headers_require_a_paired_provider_input(self):
        names = ["abstract", "creator-rows", "store-providers", "service-discovery", "suite"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["store-providers"][VERSIONS[-1]].remove(3)
        for site, (owner, method) in zip(self.plan["sites"], [
            ("TypeAnalyzer", "nestedTypes"), ("MetadataGenerator", "emitNestedHeaders"),
            ("ClassAnalyzer", "companionDeclaration"), ("ClassAnalyzer", "companionDeclaration"),
        ]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:4]],
                         [["store-providers", "suite", "service-discovery", "creator-rows"]] * 3
                         + [["service-discovery", "suite", "creator-rows", "abstract"]])

    def test_signature_headers_keep_class_observers_for_queries_and_the_unpaired_version(self):
        plan = population("abcdef")
        names = ["mail-annotations", "suite", "class-queries", "service-discovery", "shelf"]
        hits = {name: {v: list(range(6)) for v in VERSIONS} for name in names}
        hits["shelf"][VERSIONS[-1]].remove(5)
        for site, (owner, method) in zip(plan["sites"], [
            ("SignatureHeaders", "collect"), ("MetadataGenerator", "emitSignatureHeaders"),
            ("AnnotationAccess", "signatureHeaders$lambda$0$0"), ("AnnotationAccess", "classLookup"),
            ("ClassAnalyzer", "hasClassAnnotationTable"), ("AnnotationAccess", "classLookup"),
        ]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:6]],
                         [["service-discovery", "suite", "class-queries", "shelf"]] * 5
                         + [["service-discovery", "suite", "class-queries", "mail-annotations"]])

    def test_discovery_keeps_the_older_class_queries_when_both_have_paired_coverage(self):
        names = ["class-queries", "service-discovery", "suite", "replacement"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["service-discovery"][VERSIONS[-1]].remove(4)
        for site, (owner, method) in zip(self.plan["sites"], [
            ("AnnotationAccess", "classLookup"), ("AnnotationAccess", "inspectHierarchy"),
            ("LiteralAnalyzer", "getAnnotationLookup"), ("IndexScope", "classModifiers"),
            ("AnnotationAccess", "classLookup"),
        ]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:5]],
                         [["service-discovery", "suite", "class-queries", "replacement"]] * 3
                         + [["replacement", "suite", "class-queries", "service-discovery"],
                            ["class-queries", "suite", "replacement"]])

    def test_changed_binary_markers_complement_local_annotation_reads(self):
        names = ["post-arguments", "release-marks", "enum-layers", "mail-annotations", "suite"]
        hits = {name: {v: list(range(4)) for v in VERSIONS} for name in names}
        hits["release-marks"][VERSIONS[-1]].remove(3)
        for site, (owner, method) in zip(self.plan["sites"], [
            ("AnnotationAccess", "replaceable$lambda$0"), ("MemberGenerator", "memberAnnotations"),
            ("AnnotationAccess", "containsEnumArray"), ("AnnotationAccess", "containsEnumArray"),
        ]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:4]],
                         [["mail-annotations", "suite", "release-marks", "post-arguments"]] * 2
                         + [["enum-layers", "suite", "release-marks", "post-arguments"],
                            ["enum-layers", "suite", "post-arguments", "mail-annotations"]])

    def test_top_level_inputs_complement_bound_accessors_within_the_hybrid_budget(self):
        names = ["enum-layers", "post-arguments", "mail-annotations", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["mail-annotations"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["mayInitializeEnum", "containsEnumArray", "mayOmitEnum"]):
            for target in site["targets"].values():
                target["path"] = "AnnotationAccess.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual(table[0]["planned"], ["mail-annotations", "suite", "post-arguments", "enum-layers"])
        self.assertEqual(table[1]["planned"], ["enum-layers", "suite", "post-arguments"])
        self.assertEqual(table[2]["planned"][0], "enum-layers")

    def test_member_annotation_timing_requires_paired_coverage(self):
        names = ["enum-layers", "member-contract", "mail-annotations"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["mail-annotations"][VERSIONS[-1]].remove(4)
        for site, (owner, method) in zip(self.plan["sites"], [
            ("AnnotationAccess", "mayInitializeEnum"), ("AnnotationAccess", "needsAnnotationScan$lambda$0$loadsEnum"),
            ("MemberGenerator", "memberAnnotations"), ("MetadataGenerator", "constructors"),
            ("AnnotationAccess", "needsAnnotationScan"),
        ]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:5]], [["mail-annotations"]] * 4 + [["member-contract"]])

    def test_enum_initialization_checks_nested_and_direct_arguments(self):
        names = ["array-roles", "enum-layers"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["enum-layers"][VERSIONS[-1]] = [0, 1, 3]
        for site, method in zip(self.plan["sites"], [
            "mayOmitEnum", "containsEnumArray", "needsInitialization", "canRead",
        ]):
            for target in site["targets"].values():
                target["path"] = "AnnotationAccess.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:4]],
                         [["enum-layers"], ["enum-layers"], ["array-roles"], ["array-roles"]])

    def test_local_defaults_pair_nullable_inputs_with_independent_initialization_order(self):
        names = ["masks", "omissions", "suite", "publish-order", "delivery-draft"]
        hits = {name: {v: list(range(4)) for v in VERSIONS} for name in names}
        hits["delivery-draft"][VERSIONS[0]].remove(2)
        for site, method in zip(self.plan["sites"], ["localCall", "kind", "kind", "kotlinCall"]):
            for target in site["targets"].values():
                target["path"] = "InvokerGenerator.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:4]], [
            ["delivery-draft", "suite", "publish-order"], ["delivery-draft", "suite", "publish-order"],
            ["publish-order", "suite", "masks"], ["omissions", "suite", "masks"],
        ])

    def test_wide_inherited_defaults_use_value_class_projection_only_on_paired_hits(self):
        names = ["masks", "suite", "bill-totals"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["bill-totals"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["inheritedArguments", "inheritedArguments", "continuation"]):
            for target in site["targets"].values():
                target["path"] = "InvokerGenerator.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["bill-totals", "suite", "masks"], ["masks", "suite"], ["masks", "suite", "bill-totals"]])

    def test_default_dispatch_retains_the_suspend_boundary_when_only_masks_hits(self):
        names = ["masks", "omissions", "suite"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["omissions"][VERSIONS[-1]] = [0, 1, 3]
        for site, owner, method in zip(self.plan["sites"], [
            "InvokerGenerator", "DefaultArguments", "DefaultArguments", "InvokerGenerator",
        ], ["kotlinCall", "defaultOwner", "analyzeDefaults", "continuation"]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:4]], [["omissions"], ["omissions"], ["masks"], ["masks"]])

    def test_indexed_risk_prefers_class_queries_only_for_paired_sites(self):
        names = ["related-indexed", "class-queries", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["class-queries"][VERSIONS[-1]] = [0, 2]
        for site, method in zip(self.plan["sites"], ["indexCovers", "indexCovers", "analyze"]):
            for target in site["targets"].values():
                target["path"] = "LiteralAnalyzer.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["class-queries", "suite"], ["related-indexed", "suite"], ["related-indexed", "suite"],
        ])

    def test_public_fallback_risk_distinguishes_indexable_and_restricted_lookups(self):
        names = ["restricted", "slots", "bindings"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        for site, owner, method in zip(self.plan["sites"], [
            "AccessibilityAnalyzer", "ParameterLayout", "AccessibilityAnalyzer",
        ], ["supportsAccessors", "hasPropertyShape", "canGenerateInvoker"]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]], [["bindings"], ["bindings"], ["restricted"]])

    def test_compact_metadata_keeps_class_and_callable_facts(self):
        names = ["slots", "facts", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        for site, method in zip(self.plan["sites"], ["hasPlainClassFacts", "hasPlainSignature", "hasStandardAnyParameters"]):
            for target in site["targets"].values():
                target["path"] = "CompactMetadata.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]], [["facts"], ["facts"], ["slots"]])

    def test_factory_overload_proof_needs_the_local_and_binary_constructor_contract(self):
        names = ["module", "links", "factory-keys", "related-indexed", "suite"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["factory-keys"][VERSIONS[-1]].remove(2)
        for i, site in enumerate(self.plan["sites"][:4]):
            site["method"] = "getUniqueFactory" if i == 0 else "factory"
            for target in site["targets"].values():
                target["path"] = "QuerySpecialization.kt" if i in (1, 2) else "LiteralAnalyzer.kt"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([r["planned"] for r in table[:4]],
                         [["factory-keys"], ["factory-keys"], ["module"], ["related-indexed"]])

    def test_dependency_rejection_prefers_an_isolated_failure_contract_on_both_versions(self):
        names = ["creation", "creation-full", "rejections", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["creation-full"][VERSIONS[-1]].remove(1)
        hits["rejections"][VERSIONS[0]] = [0]
        for site in self.plan["sites"][:3]:
            for target in site["targets"].values():
                target["path"] = "LiteralAnalyzer.kt"
            site["method"] = "rejectDependencyCreation"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["rejections", "suite", "creation-full"], ["creation", "suite"], ["creation-full", "suite", "creation"],
        ])

    def test_recursive_java_bounds_complement_array_and_kotlin_projections_on_paired_hits(self):
        names = ["java-arrays", "projection-views", "java-bounds", "suite"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["java-bounds"][VERSIONS[-1]].remove(2)
        methods = ["inheritedSignature", "withInheritedVariance", "withInheritedVariance",
                   "redundantProjection", "registeredType"]
        files = ["InheritedTypes"] * 3 + ["TypeAnalyzer", "GenericTokens"]
        for site, method, file in zip(self.plan["sites"], methods, files, strict=True):
            for target in site["targets"].values():
                target["path"] = file + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table], [
            ["java-bounds", "suite", "java-arrays"], ["java-bounds", "suite", "java-arrays"],
            ["java-arrays", "suite", "projection-views"], ["projection-views", "suite", "java-bounds"],
            ["projection-views", "suite", "java-arrays"],
        ])

    def test_jvm_ancestor_queries_need_both_compilers_and_leave_metadata_restore_alone(self):
        names = ["catalog", "portable-binary", "portable-parents"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["portable-parents"][VERSIONS[-1]].remove(3)
        methods = ["read", "blockedByModule", "concealedPackages_delegate$lambda$0", "read", "restore"]
        for site, method in zip(self.plan["sites"], methods, strict=True):
            for target in site["targets"].values():
                target["path"] = "PortableJvmTokens.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table],
                         [["portable-parents"]] * 3 + [["portable-binary"]] * 2)

    def test_binary_portable_tags_keep_inaccessible_lookups_and_missing_tokens_separate(self):
        names = ["catalog", "portable-binary", "portable-tags"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["portable-tags"][VERSIONS[-1]].remove(3)
        methods = ["publish", "publishAnnotations", "savedAnnotations", "restore", "read"]
        for site, method in zip(self.plan["sites"], methods, strict=True):
            for target in site["targets"].values():
                target["path"] = "PortableJvmTokens.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table],
                         [["portable-tags"]] * 3 + [["portable-binary"]] * 2)

    def test_jvm_aliases_and_the_local_class_filter_have_separate_consumers(self):
        names = ["catalog", "portable-views", "portable", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["portable-views"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["matchesSubtype", "matchesSubtype", "describeIfSelected"]):
            for target in site["targets"].values():
                target["path"] = "Portable.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]], [["portable-views"], ["portable"], ["portable"]])

    def test_literal_catalog_selection_checks_the_typed_filters_on_both_versions(self):
        names = ["catalog", "portable-binary", "portable-filter", "portable-factories", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["portable-filter"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["visitCall", "visitCall", "describe"]):
            for target in site["targets"].values():
                target["path"] = "Portable.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["portable-filter", "suite", "portable-factories", "portable-binary"],
            ["portable-factories", "suite", "portable-binary", "catalog"],
            ["portable-factories", "suite", "catalog", "portable-binary"],
        ])

    def test_dynamic_filters_keep_factories_and_the_saved_annotation_reader(self):
        names = ["catalog", "portable", "portable-binary", "portable-filter", "portable-choice",
                 "portable-factories", "portable-tags", "suite"]
        hits = {name: {v: list(range(4)) for v in VERSIONS} for name in names}
        hits["portable-choice"][VERSIONS[-1]].remove(3)
        for site, method in zip(self.plan["sites"], ["visitCall", "describe", "describeIfSelected", "describeIfSelected"]):
            for target in site["targets"].values():
                target["path"] = "Portable.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:4]], [
            ["portable-filter", "suite", "portable-choice", "portable-factories"],
            ["portable-factories", "suite", "portable-choice", "catalog"],
            ["portable", "suite", "portable-tags", "portable-choice"],
            ["portable", "suite", "portable-tags", "portable-binary"],
        ])

    def test_selected_catalogs_can_check_retention_before_inaccessible_annotations(self):
        names = ["catalog", "portable-binary", "portable", "portable-tags", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["portable-tags"][VERSIONS[-1]].remove(2)
        for site, method in zip(self.plan["sites"], ["lower", "describeIfSelected", "lower"]):
            for target in site["targets"].values():
                target["path"] = "Portable.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["portable-tags", "suite", "portable-binary", "catalog"],
            ["portable", "suite", "portable-tags", "portable-binary"],
            ["portable-binary", "suite", "catalog", "portable"],
        ])

    def test_plain_annotation_defaults_are_checked_from_outside_the_library(self):
        names = ["foreign-defaults", "array-roles", "columns", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["foreign-defaults"][VERSIONS[-1]].remove(1)
        for site in self.plan["sites"][:3]:
            for target in site["targets"].values():
                target["path"] = "AnnotationAccess.kt"
            site["method"] = "canRead"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["foreign-defaults"], ["columns"], ["foreign-defaults"]])
        hits["nested-defaults"] = {VERSIONS[0]: [0, 1], VERSIONS[-1]: [0, 1, 2]}
        table = route(self.plan, hits, self.previous, [*names, "nested-defaults"], shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["nested-defaults", "suite", "foreign-defaults"], ["nested-defaults", "suite", "columns"],
                          ["foreign-defaults", "suite", "columns"]])

    def test_java_constructor_observers_must_support_both_target_compilers(self):
        names = ["jvm-factories", "related-indexed", "creation-full", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["jvm-factories"][VERSIONS[-1]].remove(1)
        for site in self.plan["sites"][:3]:
            for target in site["targets"].values():
                target["path"] = "LiteralAnalyzer.kt"
            site["method"] = "analyze"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["jvm-factories"], ["related-indexed"], ["jvm-factories"]])

    def test_denied_creation_reaches_the_initializer_and_nested_class_controls(self):
        names = ["restricted", "suite", "jvm-factories", "creation-full", "rejections"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["jvm-factories"][VERSIONS[-1]].remove(2)
        sites = [("AccessibilityAnalyzer", "requiresJvmAccess"), ("QuerySpecialization", "creation"),
                 ("CompilerSymbols", "illegalAccess_delegate$lambda$0")]
        for site, (owner, method) in zip(self.plan["sites"], sites):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["rejections", "suite", "jvm-factories"]] * 2 + [["rejections", "suite", "creation-full"]])

    def test_detached_metadata_precedes_the_same_file_relay_only_on_paired_hits(self):
        names = ["restricted", "suite", "parent-rows", "local-rows", "detached-rows", "rejections"]
        hits = {name: {v: [0, 1, 2, 3, 4] for v in VERSIONS} for name in names}
        hits["detached-rows"][VERSIONS[-1]].remove(3)
        methods = ["needsParentRow", "hasLocalType", "requiresOwner", "hasLocalAnnotation", "requiresJvmAccess"]
        for site, method in zip(self.plan["sites"], methods):
            for target in site["targets"].values():
                target["path"] = "AccessibilityAnalyzer.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:5]],
                         [["detached-rows", "suite", "local-rows"]] * 3 +
                         [["local-rows", "suite", "parent-rows"], ["rejections", "suite", "detached-rows"]])

    def test_dependency_stability_pairs_creation_with_its_public_fallback_report(self):
        names = ["creation", "creation-full", "internal-paths", "suite", "derivations"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["derivations"] = {v: [2] for v in VERSIONS}
        hits["creation-full"][VERSIONS[-1]].remove(1)
        for site in self.plan["sites"][:3]:
            for target in site["targets"].values():
                target["path"] = "QuerySpecialization.kt"
            site["method"] = "stable"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["creation-full", "suite", "creation"], ["creation", "suite", "internal-paths"],
            ["derivations", "suite", "creation-full"],
        ])

    def test_module_stability_prefers_incremental_warnings_after_inherited_and_hidden_inputs(self):
        names = ["origin-queries", "suite", "module", "java-history", "scope", "hidden"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        for name in ("scope", "hidden"):
            hits[name] = {v: [2] for v in VERSIONS}
        hits["java-history"][VERSIONS[-1]].remove(1)
        for site in self.plan["sites"][:3]:
            for target in site["targets"].values():
                target["path"] = "QuerySpecialization.kt"
            site["method"] = "stable"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["java-history", "suite", "origin-queries"], ["suite", "origin-queries", "module"],
            ["scope", "suite", "hidden"],
        ])
        # A factory fallback can also reach the member checks. Preserve their earlier witnesses.
        names.append("factory-keys")
        hits["factory-keys"] = {v: [0, 1, 2] for v in VERSIONS}
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["java-history", "suite", "factory-keys"], ["factory-keys", "suite", "origin-queries"],
            ["scope", "suite", "hidden"],
        ])

    def test_only_a_second_compilation_can_observe_a_replaced_parent(self):
        names = ["scope", "replacement", "derivations", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["replacement"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["markerOrClass", "markerOrClass", "classModifiers"]):
            for target in site["targets"].values():
                target["path"] = "IndexScope.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]], [["replacement"], ["scope"], ["replacement"]])

    def test_lite_parents_complement_class_queries_only_for_paired_class_flags(self):
        names = ["lite-parents", "suite", "published-types", "class-queries", "service-discovery", "replacement"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["lite-parents"][VERSIONS[-1]].remove(1)
        for i, site in enumerate(self.plan["sites"][:3]):
            for target in site["targets"].values():
                target["path"] = "IndexScope.kt" if i < 2 else "AnnotationAccess.kt"
            site["method"] = "classModifiers" if i < 2 else "inspectHierarchy"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["lite-parents", "suite", "replacement", "class-queries"],
            ["replacement", "suite", "class-queries", "service-discovery"],
            ["service-discovery", "suite", "published-types", "class-queries"],
        ])

    def test_marker_edges_keep_the_replaced_parent_as_an_independent_input(self):
        names = ["scope", "replacement", "suite", "marker-edges"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["marker-edges"][VERSIONS[-1]].remove(2)
        methods = ["markerOrClass", "hasOnlyMarkerInterfaces", "markerOrClass", "classModifiers"]
        for site, method in zip(self.plan["sites"], methods):
            for target in site["targets"].values():
                target["path"] = "IndexScope.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:4]],
                         [["marker-edges", "suite", "replacement"]] * 2 + [["replacement", "suite", "scope"]] * 2)

    def test_missing_external_parent_coverage_never_beats_a_paired_input(self):
        names = ["scope", "derivations", "inherited", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["derivations"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["linksMembers", "origin", "markerOrClass"]):
            for target in site["targets"].values():
                target["path"] = "IndexScope.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]], [["derivations"], ["scope"], ["scope"]])

    def test_member_origins_complement_constructor_and_parameter_observers(self):
        names = ["suite", "scope", "inherited", "hidden", "origin-queries", "jvm-factories", "related-indexed",
                 "method-parameters", "method-owners", "mixer", "internal-paths"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["origin-queries"][VERSIONS[-1]].remove(1)
        sites = [("IndexScope", "origin"), ("IndexScope", "indexed"), ("IndexScope", "inCurrentModule"),
                 ("LiteralAnalyzer", "analyze"), ("CallableOperations", "callables")]
        for site, (file, method) in zip(self.plan["sites"], sites):
            for target in site["targets"].values():
                target["path"] = file + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table], [
            ["origin-queries", "suite", "scope", "inherited"],
            ["scope", "suite", "inherited", "hidden"],
            ["origin-queries", "suite", "hidden", "internal-paths"],
            ["jvm-factories", "suite", "related-indexed", "origin-queries"],
            ["method-parameters", "suite", "mixer", "origin-queries"],
        ])
        hits["hidden"][VERSIONS[-1]].remove(2)
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual(table[2]["planned"], ["origin-queries", "suite", "internal-paths", "inherited"])

    def test_unindexed_parent_and_companion_only_use_compatible_full_observers(self):
        names = ["inherited", "links", "compatibility", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["compatibility"][VERSIONS[-1]].remove(1)
        methods = [("ClassAnalyzer.kt", "hasAccessibleCompanionField"), ("ParentGenerator.kt", "live"),
                   ("QuerySpecialization.kt", "invocation")]
        for site, (source, method) in zip(self.plan["sites"], methods):
            for target in site["targets"].values():
                target["path"] = source
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]], [["compatibility"], ["inherited"], ["compatibility"]])

    def test_nested_annotation_defaults_require_a_second_compilation(self):
        names = ["binary-slots", "columns", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["columns"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["referencesClass", "hasPrivateDefault", "needsAnnotationAccessor"]):
            for target in site["targets"].values():
                target["path"] = "ClassAnalyzer.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]], [["columns"], ["binary-slots"], ["columns"]])
        names.append("message-formats")
        for profile in names:
            hits[profile] = {v: [0, 1, 2, 3] for v in VERSIONS}
        hits["message-formats"][VERSIONS[-1]].remove(2)
        helper = self.plan["sites"][3]
        for target in helper["targets"].values():
            target["path"] = "ClassAnalyzer.kt"
        helper["method"] = "needsAnnotationAccessor$lambda$0"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:4]],
                         [["message-formats"], ["columns"], ["columns"], ["message-formats"]])
        names.append("published-defaults")
        hits["published-defaults"] = {v: [1, 2, 3] for v in VERSIONS}
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:4]],
                         [["message-formats"], ["published-defaults"], ["columns"], ["message-formats"]])

    def test_related_lookups_use_retention_edits_only_when_both_compilers_record_them(self):
        names = ["literals", "java-history", "retention-history", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["retention-history"][VERSIONS[-1]].remove(1)
        for i, site in enumerate(self.plan["sites"][:3]):
            site["method"] = "record" if i < 2 else "ancestry"
            for target in site["targets"].values():
                target["path"] = "IncrementalLookups.kt"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([r["planned"] for r in table[:3]], [["retention-history"], ["java-history"], ["java-history"]])

    def test_multifile_binary_keys_require_paired_reach_and_leave_lite_completeness_separate(self):
        names = ["facades", "handles", "bindings", "facade-keys", "suite"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["facade-keys"][VERSIONS[-1]].remove(2)
        methods = ["getMultifileFacade", "referenceTarget", "referenceTarget", "analyze"]
        for site, method in zip(self.plan["sites"], methods):
            for target in site["targets"].values():
                target["path"] = "ReferenceGenerator.kt" if method == "referenceTarget" else "FileAnalyzer.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([r["planned"] for r in table[:4]],
                         [["facade-keys"], ["facade-keys"], ["bindings"], ["facades"]])

    def test_source_and_provider_references_use_complementary_binary_observations(self):
        names = ["handles", "bindings", "source-keys", "facade-keys", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["source-keys"][VERSIONS[-1]].remove(1)
        for i, site in enumerate(self.plan["sites"][:3]):
            site["method"] = "needsKey" if i < 2 else "referenceTarget"
            for target in site["targets"].values():
                target["path"] = "ReflectionLowering.kt" if i < 2 else "ReferenceGenerator.kt"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([r["planned"][:2] for r in table[:2]], [["source-keys", "suite"], ["handles", "suite"]])
        self.assertEqual(table[2]["planned"], ["facade-keys", "suite", "source-keys"])

    def test_facade_completeness_requires_both_lite_consumers_to_reach_the_decision(self):
        names = ["scope", "facades", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["facades"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["analyze", "analyze", "collect"]):
            for target in site["targets"].values():
                target["path"] = "FileAnalyzer.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]], [["facades"], ["scope"], ["suite"]])

    def test_file_selection_uses_frozen_property_and_type_consumers_on_paired_hits(self):
        names = ["settings", "classes", "facades", "compound"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["settings"][VERSIONS[-1]] = [0, 1, 2]
        for site, method in zip(self.plan["sites"], ["indexProperty", "analyze", "collect", "analyze", "indexProperty"]):
            for target in site["targets"].values():
                target["path"] = "FileAnalyzer.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table],
                         [["settings"], ["settings"], ["classes"], ["classes"], ["compound"]])

    def test_inherited_enum_methods_use_command_help_when_paired(self):
        names = ["bindings", "commands", "accessors"]
        hits = {name: {v: [0, 1] for v in VERSIONS} for name in names}
        hits["commands"][VERSIONS[-1]] = [0]
        for site in self.plan["sites"][:2]:
            for target in site["targets"].values():
                target["path"] = "AccessibilityAnalyzer.kt"
            site["method"] = "isInheritedEnumMethod"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:2]], [["commands"], ["bindings"]])

    def test_inventory_rejects_stale_and_shadowed_routing_rules(self):
        sites = population("ab")["sites"]
        for site, method in zip(sites, ["collect$visit", "branches"]):
            site["method"] = method
            for target in site["targets"].values():
                target["path"] = "analysis/TypeAnalyzer.kt"
        visit = (re.compile(r"TypeAnalyzer\.collect\$visit$"), ["parent-shapes"])
        general = (re.compile(r"TypeAnalyzer\."), ["generic"])
        hybrid.check_preferences(sites, [visit, general])
        with self.assertRaisesRegex(ValueError, "collect"):
            hybrid.check_preferences(sites, [general, visit])
        sites[0]["method"] = "renamed"
        with self.assertRaisesRegex(ValueError, "collect"):
            hybrid.check_preferences(sites, [visit, general])
        sites[0].update(method="collect$visit", scope="bridge")
        with self.assertRaisesRegex(ValueError, "collect"):
            hybrid.check_preferences(sites, [visit, general])

    def test_java_hierarchy_warnings_complement_full_indexed_kotlin_traversal(self):
        names = ["generic", "hierarchy", "parent-shapes"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["parent-shapes"][VERSIONS[-1]] = [0, 1, 3]
        for site, method in zip(self.plan["sites"], ["parents", "collect$visit", "parents", "hasImplicitAny"]):
            for target in site["targets"].values():
                target["path"] = "TypeAnalyzer.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
        self.assertEqual([row["planned"] for row in table[:4]], [
            ["parent-shapes", "hierarchy"], ["hierarchy", "parent-shapes"],
            ["hierarchy", "generic"], ["hierarchy", "generic"],
        ])

    def test_receiver_signatures_need_annotation_observations_on_both_compilers(self):
        names = ["generic", "slots", "receiver-types"]
        hits = {name: {v: [0, 1, 2, 3, 4] for v in VERSIONS} for name in names}
        hits["receiver-types"][VERSIONS[-1]].remove(4)
        for site, owner, method in zip(self.plan["sites"], [
            "TypeAnalyzer", "TypeAnalyzer", "ParentGenerator", "CallableMetadataGenerator", "CallableMetadataGenerator",
        ], ["extensionMarker", "hasTypeMarkers", "markedEdge", "signatureTokens", "signatureTokens"]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table], [["receiver-types"]] * 4 + [["slots"]])

    def test_mutability_checks_type_equality_before_hierarchy_and_invocation(self):
        names = ["generic", "hierarchy", "suite", "collection-views"]
        hits = {name: {v: [0, 1] for v in VERSIONS} for name in names}
        hits["collection-views"][VERSIONS[0]].remove(1)
        for site in self.plan["sites"][:2]:
            for target in site["targets"].values():
                target["path"] = "TypeAnalyzer.kt"
            site["method"] = "readOnlyClass"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual(table[0]["planned"], ["collection-views", "suite", "hierarchy"])
        self.assertEqual(table[1]["planned"], ["hierarchy", "suite", "generic"])

    def test_inherited_flags_need_both_parent_orders_and_a_plain_control(self):
        names = ["slots", "suite", "member-contract", "intersections"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["intersections"][VERSIONS[-1]].remove(2)
        for site, method in zip(self.plan["sites"], ["intersectionFlags", "registrationFlags", "registrationFlags"]):
            for target in site["targets"].values():
                target["path"] = "CallableMetadataGenerator.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual(table[0]["planned"], ["intersections", "suite", "member-contract"])
        self.assertEqual(table[1]["planned"], ["member-contract", "suite", "intersections"])
        self.assertEqual(table[2]["planned"], ["member-contract", "suite", "slots"])

    def test_property_access_observes_grants_before_invoking_restricted_handles(self):
        names = ["slots", "suite", "accessors", "access-grants"]
        hits = {name: {v: [0, 1] for v in VERSIONS} for name in names}
        hits["access-grants"][VERSIONS[1]].remove(1)
        for site in self.plan["sites"][:2]:
            for target in site["targets"].values():
                target["path"] = "CallableModifiers.kt"
            site["method"] = "accessBits"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual(table[0]["planned"], ["access-grants", "suite", "accessors"])
        self.assertEqual(table[1]["planned"], ["accessors", "suite", "slots"])

    def test_function_flags_prefer_declared_modifiers_to_parameter_shapes(self):
        names = ["slots", "suite", "bridges", "actions", "intersections"]
        hits = {name: {v: [0, 1] for v in VERSIONS} for name in names}
        hits["actions"][VERSIONS[0]].remove(1)
        for site in self.plan["sites"][:2]:
            for target in site["targets"].values():
                target["path"] = "CallableModifiers.kt"
            site["method"] = "functionFlags"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual(table[0]["planned"], ["actions", "suite", "bridges"])
        self.assertEqual(table[1]["planned"], ["bridges", "suite", "intersections"])

    def test_modifier_observations_include_the_receiver_marker_alongside_callable_flags(self):
        names = ["actions", "slots", "receiver-types", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["receiver-types"][VERSIONS[-1]].remove(2)
        for site, owner in zip(self.plan["sites"], ["CallableModifiers", "ParameterLayout", "ParameterLayout"]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = "modifierBits"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["actions", "suite", "receiver-types"]] * 2 + [["actions", "suite", "slots"]])

    def test_callable_modifiers_cover_property_and_accessor_visibility(self):
        names = ["abstract", "receiver-types", "slots", "access-grants", "suite", "actions"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["access-grants"][VERSIONS[0]].remove(1)
        hits["receiver-types"][VERSIONS[-1]].remove(2)
        for site in self.plan["sites"][:3]:
            for target in site["targets"].values():
                target["path"] = "CallableModifiers.kt"
            site["method"] = "modifierBits"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["actions", "suite", "receiver-types", "access-grants"],
            ["actions", "suite", "receiver-types", "slots"],
            ["actions", "suite", "access-grants", "slots"],
        ])

    def test_callable_modifiers_select_inner_constructors_only_with_paired_hits(self):
        names = ["actions", "suite", "access-grants", "outer-local", "receiver-types"]
        hits = {name: {v: [0, 1] for v in VERSIONS} for name in names}
        hits["outer-local"][VERSIONS[-1]].remove(1)
        for site in self.plan["sites"][:2]:
            for target in site["targets"].values():
                target["path"] = "CallableModifiers.kt"
            site["method"] = "modifierBits"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:2]], [
            ["actions", "suite", "receiver-types", "outer-local"],
            ["actions", "suite", "receiver-types", "access-grants"],
        ])

    def test_inherited_array_bounds_require_both_versions_and_keep_the_generic_route(self):
        names = ["java-arrays", "generic", "suite", "array-bounds"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["array-bounds"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["arrayClassType", "arrayClassType", "classToken", "array"]):
            for target in site["targets"].values():
                target["path"] = "GenericTokens.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:4]],
                         [["array-bounds", "suite", "generic"], ["generic", "suite", "java-arrays"],
                          ["generic", "suite", "java-arrays"], ["array-bounds", "suite", "generic"]])

    def test_generic_declarations_pair_member_invocation_with_the_binary_inventory(self):
        names = ["generic", "suite", "generic-registry", "definite", "java-arrays", "receiver-types"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["generic-registry"][VERSIONS[-1]].remove(2)
        for site, method in zip(self.plan["sites"], ["declare", "token", "declare", "classToken", "containsFlexibleArray"]):
            for target in site["targets"].values():
                target["path"] = "TypeAnalyzer.kt" if method == "containsFlexibleArray" else "GenericTokens.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([r["planned"][:3] for r in table[:3]], [
            ["generic", "suite", "generic-registry"], ["generic", "suite", "generic-registry"],
            ["generic", "suite", "definite"],
        ])
        self.assertEqual(table[3]["planned"], ["generic", "suite", "generic-registry", "java-arrays"])
        self.assertEqual(table[4]["planned"], ["java-arrays", "suite", "generic", "receiver-types"])
        names.append("collection-views")
        hits["collection-views"] = {v: list(range(5)) for v in VERSIONS}
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual(table[3]["planned"], ["generic", "suite", "collection-views", "generic-registry"])
        self.assertEqual(table[4]["planned"], ["java-arrays", "suite", "generic", "receiver-types"])

    def test_declaration_scans_and_getter_visibility_need_different_paired_inputs(self):
        names = ["array-roles", "slots", "defaults", "member-contract"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["member-contract"][VERSIONS[-1]].remove(4)
        for site, owner, method in zip(self.plan["sites"], [
            "MetadataGenerator", "DefaultMemberVisitor", "CallableMetadataGenerator", "MetadataGenerator", "MetadataGenerator",
        ], ["emitEnumStatics", "getInternalEnumEntriesGetter", "emitGetterAnnotations", "emitMembers$lambda$0", "emitEnumStatics"]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
        self.assertEqual([row["planned"] for row in table], [
            ["array-roles", "member-contract"], ["member-contract", "defaults"],
            ["member-contract", "slots"], ["member-contract", "slots"], ["array-roles", "defaults"],
        ])
        hits["route-registry"] = {v: list(range(5)) for v in VERSIONS}
        names.append("route-registry")
        for covered, second in ((True, "route-registry"), (False, "slots")):
            if not covered:
                hits["route-registry"][VERSIONS[-1]].remove(3)
            table = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
            self.assertEqual(table[3]["planned"], ["member-contract", second])
            self.assertEqual(table[2]["planned"], ["member-contract", "slots"])

    def test_hierarchy_traversal_and_live_replacement_need_different_inputs(self):
        names = ["generic", "inherited", "hierarchy"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        for site, owner, method in zip(self.plan["sites"], [
            "TypeAnalyzer", "ParentGenerator", "ParentGenerator", "GenericTokens",
        ], ["collect$visit", "typed", "live", "lower"]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:4]],
                         [["hierarchy"], ["hierarchy"], ["inherited"], ["generic"]])

    def test_packet_edges_needs_both_compilers_and_keeps_indexed_parent_rows_separate(self):
        names = ["hierarchy", "compatibility", "packet-edges"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        for site, (source, method) in zip(self.plan["sites"], [
            ("TypeAnalyzer", "branches"), ("TypeAnalyzer", "collect"), ("TypeAnalyzer", "relatedClasses"),
            ("ParentGenerator", "typed"), ("ParentGenerator", "rows"),
        ], strict=True):
            for target in site["targets"].values():
                target["path"] = source + ".kt"
            site["method"] = method
        hits["packet-edges"][VERSIONS[-1]].remove(2)
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table], [
            ["packet-edges"], ["packet-edges"], ["compatibility"], ["packet-edges"], ["compatibility"],
        ])

    def test_queries_keep_reporting_after_an_annotation_or_supertype_path_falls_back(self):
        names = ["array-roles", "links", "hierarchy", "compatibility", "class-queries", "suite"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        for site, (source, method) in zip(self.plan["sites"], [
            ("ClassAnalyzer", "hasClassAnnotationTable"), ("AnnotationAccess", "constructor"),
            ("ParentGenerator", "typed"), ("ParentGenerator", "branches"), ("ParentGenerator", "rows"),
        ], strict=True):
            for target in site["targets"].values():
                target["path"] = source + ".kt"
            site["method"] = method
        expected = ["class-queries"] * 2 + ["compatibility"] * 3
        alternate = ["array-roles", "array-roles", "hierarchy", "links", "hierarchy"]
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table],
                         [[first, "suite", other] for first, other in zip(expected, alternate, strict=True)])
        hits["class-queries"][VERSIONS[-1]] = [2]
        hits["compatibility"][VERSIONS[0]] = [0]
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table], [[name] for name in alternate])

    def test_visibility_lowering_observes_warnings_with_full_installed(self):
        names = ["defaults", "suite", "compatibility"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["compatibility"][VERSIONS[-1]].remove(2)
        for site, source in zip(self.plan["sites"], ["ConstantFolding", "ConstantGenerator", "ConstantGenerator"]):
            for target in site["targets"].values():
                target["path"] = source + ".kt"
            site["method"] = "foldConstant" if source == "ConstantFolding" else "emitConstant"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["compatibility", "suite"], ["compatibility", "suite"], ["suite", "defaults"]])

    def test_shared_reference_eligibility_checks_binary_keys_where_both_compilers_reach_them(self):
        names = ["keys", "handles", "suite", "catalog-keys"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["catalog-keys"][VERSIONS[-1]].remove(2)
        hits["keys"][VERSIONS[0]].remove(3)
        methods = ["supported", "isSimpleOwner", "supported", "isSimpleOwner", "isSimpleGetter"]
        for site, method in zip(self.plan["sites"], methods):
            for target in site["targets"].values():
                target["path"] = "SharedReferences.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([r["planned"] for r in table], [
            ["keys", "suite", "catalog-keys"], ["keys", "suite", "catalog-keys"],
            ["keys", "suite", "handles"], ["catalog-keys", "suite", "handles"], ["keys", "suite", "handles"],
        ])

    def test_getter_selection_keeps_reference_keys_and_adds_mutability_when_paired(self):
        names = ["keys", "handles", "suite", "access-grants"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["access-grants"][VERSIONS[-1]].remove(1)
        hits["keys"][VERSIONS[0]].remove(2)
        for site, method in zip(self.plan["sites"], ["isSimpleGetter"] * 3 + ["signature"]):
            for target in site["targets"].values():
                target["path"] = "SharedReferences.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:4]],
                         [["keys", "suite", "access-grants"], ["keys", "suite", "handles"],
                          ["access-grants", "suite", "handles"], ["keys", "suite", "handles"]])

    def test_shared_descriptors_require_reference_identity_in_addition_to_invocation(self):
        names = ["handles", "keys", "suite"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        for site, method in zip(self.plan["sites"], ["descriptor", "collectionDescriptor", "signature", "read"]):
            for target in site["targets"].values():
                target["path"] = "SharedReferences.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:4]], [["keys"]] * 3 + [["handles"]])

    def test_fusion_guards_require_real_scope_and_receiver_checks(self):
        names = ["selectors", "aliases", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["aliases"][VERSIONS[-1]].remove(2)
        for site, method in zip(self.plan["sites"], ["isSingle", "analyze", "named"]):
            for target in site["targets"].values():
                target["path"] = "MemberLookupFusion.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["aliases", "suite"], ["aliases", "suite"], ["selectors", "suite"]])

    def test_callable_and_parameter_flags_need_an_observable_registry(self):
        names = ["abstract", "slots", "actions"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        for site, owner, method in zip(self.plan["sites"], [
            "CallableModifiers", "CallableModifiers", "ParameterLayout", "ClassAnalyzer",
        ], ["modifierBits", "methodBits", "modifierBits", "modifierBits"]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:4]], [["actions"]] * 3 + [["abstract"]])

    def test_static_method_flags_require_the_enum_view_on_both_targets(self):
        names = ["transfers", "slots", "actions", "suite", "member-contract"]
        hits = {name: {v: [0, 1] for v in VERSIONS} for name in names}
        hits["member-contract"][VERSIONS[0]].remove(1)
        for site in self.plan["sites"][:2]:
            for target in site["targets"].values():
                target["path"] = "CallableModifiers.kt"
            site["method"] = "methodBits"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:2]], [
            ["actions", "suite", "member-contract", "slots"],
            ["actions", "suite", "slots", "transfers"],
        ])

    def test_binary_method_modality_keeps_a_paired_annotation_probe(self):
        names = ["archived-annotations", "transfers", "actions", "slots", "suite", "bridges"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["transfers"][VERSIONS[0]].remove(1)
        hits["actions"][VERSIONS[-1]].remove(2)
        hits["slots"][VERSIONS[-1]].remove(2)
        for site in self.plan["sites"][:3]:
            for target in site["targets"].values():
                target["path"] = "CallableModifiers.kt"
            site["method"] = "methodBits"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["actions", "suite", "slots", "transfers"],
            ["actions", "suite", "slots", "archived-annotations"],
            ["transfers", "suite", "archived-annotations", "bridges"],
        ])

    def test_suspend_result_routes_require_both_versions_to_exercise_the_branch(self):
        names = ["handles", "suspend-results"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["suspend-results"][VERSIONS[-1]].remove(2)
        methods = ["result", "coroutineSuspended_delegate$lambda$0", "result", "privateInvoker"]
        for site, method in zip(self.plan["sites"], methods):
            for target in site["targets"].values():
                target["path"] = "CompilerSymbols.kt" if method.startswith("coroutine") else "SuspendViews.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:4]],
                         [["suspend-results"], ["suspend-results"], ["handles"], ["handles"]])

    def test_value_class_arguments_use_the_erased_slot_control_only_with_paired_hits(self):
        names = ["handles", "slots", "suite", "bridges", "parcel-rates"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["parcel-rates"][VERSIONS[-1]].remove(2)
        for i, site in enumerate(self.plan["sites"][:4]):
            for target in site["targets"].values():
                target["path"] = "ReferenceGenerator.kt" if i == 0 else "ParameterLayout.kt"
            site["method"] = ["argument", "unboxesValue", "unboxesValue", "modifierBits"][i]
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:4]], [
            ["parcel-rates", "suite", "handles"], ["parcel-rates", "suite", "slots"],
            ["slots", "suite", "bridges"], ["slots", "suite", "bridges"],
        ])

    def test_typed_constructors_check_argument_rejection_before_a_valid_call(self):
        names = ["handles", "ticket-sales", "suite", "bridges"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["ticket-sales"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["prepareConstructorEntry", "prepareConstructorEntry", "wrapper"]):
            for target in site["targets"].values():
                target["path"] = "ReferenceGenerator.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["ticket-sales", "suite", "handles"], ["handles", "suite", "bridges"],
            ["handles", "suite", "ticket-sales"],
        ])

    def test_typed_invocation_checks_use_actual_jvm_callbacks(self):
        names = ["handles", "callbacks", "bridges"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["callbacks"][VERSIONS[-1]].remove(2)
        for i, site in enumerate(self.plan["sites"][:3]):
            for target in site["targets"].values():
                target["path"] = "CompilerSymbols.kt" if i == 1 else "ReferenceGenerator.kt"
            site["method"] = "jvmFunction" if i == 1 else "checkedArgument"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]], [["callbacks"], ["callbacks"], ["handles"]])
        names += ["job-binding", "suite"]
        hits["job-binding"] = {v: [0, 1, 2] for v in VERSIONS}
        hits["job-binding"][VERSIONS[0]].remove(2)
        hits["suite"] = {v: [0, 1, 2] for v in VERSIONS}
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["callbacks", "suite", "job-binding"], ["callbacks", "suite", "handles"],
            ["handles", "suite", "bridges"],
        ])
        names.append("ledger-totals")
        hits["ledger-totals"] = {v: [0, 1, 2] for v in VERSIONS}
        hits["ledger-totals"][VERSIONS[-1]].remove(2)
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["callbacks", "suite", "ledger-totals", "job-binding"],
            ["callbacks", "suite", "handles", "bridges"], ["handles", "suite", "bridges"],
        ])

    def test_generic_jvm_slots_use_the_bound_sensitive_input_on_both_compilers(self):
        names = ["handles", "bridges", "definite", "slots"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["definite"][VERSIONS[-1]] = [0, 2]
        for i, site in enumerate(self.plan["sites"][:4]):
            for target in site["targets"].values():
                target["path"] = "ReferenceGenerator.kt" if i < 2 else "ParameterLayout.kt"
            site["method"] = "slotType"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:4]], [["definite"], ["bridges"]] * 2)

    def test_boxed_slots_prefer_rejection_then_use_the_platform_nullability_transcript(self):
        names = ["platform-types", "java-arrays", "numeric-slots"]
        hits = {name: {v: list(range(4)) for v in VERSIONS} for name in names}
        hits["numeric-slots"][VERSIONS[-1]] = [0, 1]
        for site, method in zip(self.plan["sites"], ["slotType", "differentErasure"] * 2):
            for target in site["targets"].values():
                target["path"] = "ParameterLayout.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:4]],
                         [["numeric-slots"], ["numeric-slots"], ["platform-types"], ["platform-types"]])

    def test_binary_annotation_profiles_prioritize_their_consumer_operations(self):
        names = ["binary-layout", "binary-labels", "indexed-layout", "binary-arguments"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        operations = [("InheritedAnnotations", "matches"), ("AnnotationFactory", "elementReader"),
                      ("BinaryAnnotationArrays", "visit")]
        for site, (source, method) in zip(self.plan["sites"], operations):
            for target in site["targets"].values():
                target["path"] = source + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["binary-arguments"], ["indexed-layout"], ["binary-labels"]])

    def test_jar_and_directory_lookups_need_their_own_paired_coverage(self):
        names = ["binary-arguments", "archived-annotations"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["archived-annotations"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["defaultImpls", "defaultImpls", "argumentDescriptor"]):
            for target in site["targets"].values():
                target["path"] = "InheritedAnnotations.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["archived-annotations", "binary-arguments"], ["binary-arguments"], names])

    def test_binary_receivers_require_paired_reach_before_taking_priority(self):
        names = ["binary-arguments", "extension-annotations", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["extension-annotations"][VERSIONS[-1]].remove(2)
        methods = ["annotationValues", "hasReceiverAnnotations$lambda$0", "hasReceiverAnnotations"]
        for site, method in zip(self.plan["sites"], methods):
            for target in site["targets"].values():
                target["path"] = "InheritedAnnotations.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["extension-annotations"], ["extension-annotations"], ["binary-arguments"]])

    def test_callable_api_registration_checks_method_report_totals(self):
        names = ["generic", "suite", "method-owners", "method-parameters"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["method-parameters"][VERSIONS[0]].remove(2)
        for site, method in zip(self.plan["sites"], ["types", "callables", "callables"]):
            for target in site["targets"].values():
                target["path"] = "CallableOperations.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["method-parameters", "suite"], ["method-parameters", "suite"], ["method-owners", "suite"]])

    def test_declaration_selection_uses_covariant_platform_returns_only_when_both_compilers_hit(self):
        names = ["method-owners", "hierarchy", "suite", "supplier-types"]
        hits = {name: {v: list(range(4)) for v in VERSIONS} for name in names}
        hits["supplier-types"][VERSIONS[0]].remove(1)
        hits["supplier-types"][VERSIONS[-1]].remove(2)
        for site, method in zip(self.plan["sites"], ["inheritedDeclaration"] * 3 + ["annotationDeclaration"]):
            for target in site["targets"].values():
                target["path"] = "InheritedDeclaration.kt"
            site["method"] = method
        rows = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
        self.assertEqual([row["planned"] for row in rows[:4]],
                         [["supplier-types", "suite"]] + [["method-owners", "suite"]] * 3)

    def test_parent_selection_and_parameter_names_have_distinct_paired_consumers(self):
        names = ["binary-arguments", "slots", "method-parameters", "method-owners"]
        hits = {name: {v: [0, 1, 2, 3, 4] for v in VERSIONS} for name in names}
        hits["method-owners"][VERSIONS[0]].remove(3)
        operations = [("InheritedDeclaration", "annotationDeclaration"), ("ClassAnalyzer", "hasBinaryAnnotations"),
                      ("ParameterLayout", "getIndexName"), ("InheritedDeclaration", "annotationMethod"),
                      ("MethodAnnotations", "getLookupJvmMethodAnnotations")]
        for site, (source, method) in zip(self.plan["sites"], operations):
            for target in site["targets"].values():
                target["path"] = source + ".kt"
            site["method"] = method
        for method in ("annotationDeclaration", "classDeclaration", "physicalDeclaration",
                       "reflectiveDeclaration", "reflectiveSetter"):
            self.plan["sites"][0]["method"] = method
            table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
            self.assertEqual([row["planned"] for row in table[:5]],
                             [["method-owners"], ["method-parameters"], ["method-parameters"], ["binary-arguments"],
                              ["method-owners"]], method)

    def test_mutable_catalog_requires_a_paired_setter(self):
        names = ["method-owners", "access-grants", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["access-grants"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["reflectiveSetter", "reflectiveSetter", "reflectiveDeclaration"]):
            for target in site["targets"].values():
                target["path"] = "InheritedDeclaration.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["access-grants", "suite"], ["method-owners", "suite"], ["method-owners", "suite"],
        ])

    def test_setter_metadata_uses_a_consumer_with_both_fields_and_methods(self):
        names = ["method-owners", "method-parameters", "slots", "extension-annotations"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["extension-annotations"][VERSIONS[0]].remove(2)
        operations = [("ParameterLayout", "setterParameterName"), ("CallableModifiers", "isOmittedAccessor"),
                      ("InheritedAnnotations", "annotationValues")]
        for site, (source, method) in zip(self.plan["sites"], operations):
            for target in site["targets"].values():
                target["path"] = source + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:3]], [["method-parameters"]] * 3)

    def test_signature_recognition_can_fall_back_to_ordinary_dsl_implementations(self):
        names = ["dispatch", "enums", "suite", "command-factory"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["command-factory"][VERSIONS[-1]].remove(2)
        for site, method in zip(self.plan["sites"], ["signature", "classifierName", "signature"]):
            for target in site["targets"].values():
                target["path"] = "ReflectionRecognizer.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["command-factory", "suite", "dispatch"]] * 2 + [["dispatch", "suite", "enums"]])

    def test_file_initialization_requires_a_paired_observation_of_the_default(self):
        names = ["abstract", "compound", "publish-order", "suite"]
        hits = {name: {v: [0, 1] for v in VERSIONS} for name in names}
        hits["publish-order"][VERSIONS[-1]].remove(1)
        for site in self.plan["sites"][:2]:
            for target in site["targets"].values():
                target["path"] = "FileInitialization.kt"
            site["method"] = "initializationEntry"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:2]],
                         [["publish-order", "suite", "compound"], ["compound", "suite", "abstract"]])

    def test_static_object_default_probe_requires_both_compilers(self):
        names = ["reified", "static-receiver", "slots", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["static-receiver"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["isObjectReceiver", "isObjectReceiver", "modifierBits"]):
            for target in site["targets"].values():
                target["path"] = "ParameterLayout.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["static-receiver", "suite", "slots"], ["slots", "suite", "reified"],
                          ["slots", "suite", "reified"]])

    def test_member_emission_needs_a_full_backed_query_even_when_indexed_calls_succeed(self):
        names = ["bindings", "accessors", "unindexed-members", "exact-lookup", "suite"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["unindexed-members"][VERSIONS[-1]].remove(2)
        paths = ["MemberGenerator", "MemberGenerator", "MemberGenerator", "LiteralCallGenerator", "ClassEmission"]
        methods = ["collection", "callables", "property", "lowerMembers", "getEmittedByMembers"]
        for site, path, method in zip(self.plan["sites"], paths, methods, strict=True):
            site["method"] = method
            for target in site["targets"].values():
                target["path"] = path + ".kt"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([r["planned"] for r in table],
                         [["unindexed-members", "suite", "exact-lookup"]] * 2 +
                         [["exact-lookup", "suite", "accessors"]] +
                         [["unindexed-members", "suite", "exact-lookup"]] * 2)

    def test_member_emission_pairs_supertype_warnings_only_with_a_shared_observer(self):
        names = ["suite", "accessors", "job-index", "exact-lookup", "unindexed-members"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["job-index"][VERSIONS[-1]].remove(1)
        for site in self.plan["sites"]:
            site["method"] = "getEmittedByMembers"
            for target in site["targets"].values():
                target["path"] = "ClassEmission.kt"
        rows = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual(rows[0]["planned"], ["unindexed-members", "suite", "job-index", "exact-lookup"])
        self.assertEqual(rows[1]["planned"], ["unindexed-members", "suite", "exact-lookup", "accessors"])

    def test_partial_member_groups_need_both_compilers_before_taking_a_slot(self):
        names = ["bindings", "suite", "related-indexed", "shelf-views"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["shelf-views"][VERSIONS[-1]].remove(3)
        methods = ["supportsMethodIndex", "supportsPropertyIndex", "coversMembers", "coversMembers", "supportsAccessors"]
        for site, method in zip(self.plan["sites"], methods):
            for target in site["targets"].values():
                target["path"] = "CallableAnalyzer.kt" if method == "coversMembers" else "AccessibilityAnalyzer.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
        self.assertEqual([row["planned"] for row in table],
                         [["shelf-views", "suite"]] * 3 + [["related-indexed", "suite"], ["bindings", "suite"]])

    def test_literal_collections_pair_unindexed_selection_with_indexed_controls(self):
        names = ["related", "suite", "related-indexed", "unindexed-members"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["unindexed-members"][VERSIONS[-1]].remove(3)
        methods = ["constructorsFor", "analyzeCallables", "addProperties", "addProperties", "coversMembers"]
        for site, method in zip(self.plan["sites"], methods):
            for target in site["targets"].values():
                target["path"] = "CallableAnalyzer.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table],
                         [["unindexed-members", "suite", "related-indexed"]] * 3 +
                         [["related-indexed", "suite", "related"]] * 2)

    def test_lowering_reports_need_a_working_fallback_on_both_versions(self):
        names = ["links", "suite", "compound", "exact-lookup", "migration", "compatibility"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["compatibility"][VERSIONS[-1]].remove(3)
        hits["compatibility"][VERSIONS[0]].remove(4)
        for site, method in zip(self.plan["sites"], ["visitCall", "analyzeLiteral", "specialize",
                                                    "visitCall", "specialize"]):
            for target in site["targets"].values():
                target["path"] = "QuerySpecialization.kt" if method == "specialize" else "ReflectionLowering.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table],
                         [["compatibility", "suite", "migration"]] * 2 +
                         [["compatibility", "suite", "exact-lookup"], ["migration", "suite", "exact-lookup"],
                          ["exact-lookup", "suite", "links"]])

    def test_choose_full_backed_annotation_queries_only_with_paired_reach(self):
        names = ["lite", "lite-shadow", "array-roles", "feature-flags"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["feature-flags"][VERSIONS[-1]].remove(3)
        for site, owner, method in zip(self.plan["sites"], [
            "LiteralAnalyzer", "ReflectionRecognizer", "AnnotationAccess", "AnnotationAccess",
        ], ["getLite", "belongsTo", "canRead", "canRead"]):
            for target in site["targets"].values():
                target["path"] = owner + ".kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:4]], [["feature-flags"]] * 3 + [["array-roles"]])

    def test_dsl_owner_matching_preserves_the_lite_and_dispatch_alternatives(self):
        names = ["dispatch", "command-factory", "lite-shadow", "suite"]
        hits = {name: {v: [0, 1] for v in VERSIONS} for name in names}
        hits["command-factory"][VERSIONS[0]].remove(1)
        for site in self.plan["sites"][:2]:
            for target in site["targets"].values():
                target["path"] = "ReflectionRecognizer.kt"
            site["method"] = "belongsTo"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:2]],
                         [["command-factory", "suite", "lite-shadow", "dispatch"],
                          ["lite-shadow", "suite", "dispatch"]])
        names.extend(["feature-flags", "lite-owners"])
        for name in names[-2:]:
            hits[name] = {v: [0, 1] for v in VERSIONS}
        hits["lite-owners"][VERSIONS[1]].remove(1)
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:2]],
                         [["command-factory", "suite", "feature-flags", "lite-owners"],
                          ["feature-flags", "suite", "lite-shadow", "dispatch"]])

    def test_annotation_rendering_combines_nested_keys_and_enum_text_where_paired(self):
        names = ["spelling", "suite", "annotation-keys", "array-roles", "transit-labels"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["transit-labels"][VERSIONS[-1]].remove(2)
        hits["annotation-keys"][VERSIONS[0]].remove(3)
        methods = ["render", "legacyText", "versionSensitive", "render", "hash"]
        for site, method in zip(self.plan["sites"], methods, strict=True):
            for target in site["targets"].values():
                target["path"] = "AnnotationObject.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table],
                         [["annotation-keys", "suite", "transit-labels"]] * 2 +
                         [["annotation-keys", "suite", "array-roles"], ["transit-labels", "suite", "array-roles"],
                          ["annotation-keys", "suite", "array-roles"]])

    def test_annotation_text_checks_a_multi_member_label_after_singleton_shorthand(self):
        names = ["suite", "annotation-keys", "array-roles", "delivery-labels"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["delivery-labels"][VERSIONS[0]].remove(1)
        for site, method in zip(self.plan["sites"], ["text", "text", "hash"]):
            for target in site["targets"].values():
                target["path"] = "AnnotationObject.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["annotation-keys", "suite", "delivery-labels"]] +
                         [["annotation-keys", "suite", "array-roles"]] * 2)

    def test_generated_annotation_contracts_precede_array_defaults_only_on_paired_hits(self):
        names = ["spelling", "suite", "annotation-keys", "array-roles"]
        hits = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        hits["annotation-keys"][VERSIONS[-1]].remove(4)
        for site, method in zip(self.plan["sites"], ["hash", "elementHash", "equality", "render", "text"]):
            for target in site["targets"].values():
                target["path"] = "AnnotationObject.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table],
                         [["annotation-keys", "suite", "array-roles"]] * 4 + [["array-roles", "suite", "spelling"]])

    def test_primitive_rendering_keeps_the_class_and_enum_observers(self):
        names = ["histogram-keys", "array-roles", "annotation-keys", "transit-labels", "suite"]
        hits = {name: {v: [0, 1] for v in VERSIONS} for name in names}
        hits["histogram-keys"][VERSIONS[0]].remove(1)
        for site in self.plan["sites"][:2]:
            for target in site["targets"].values():
                target["path"] = "AnnotationObject.kt"
            site["method"] = "render"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:2]], [
            ["annotation-keys", "suite", "transit-labels", "histogram-keys"],
            ["annotation-keys", "suite", "transit-labels", "array-roles"],
        ])

    def test_annotation_getters_pair_reference_and_primitive_array_reads(self):
        names = ["spelling", "defaults", "suite", "histogram-keys", "array-roles"]
        hits = {name: {v: list(range(4)) for v in VERSIONS} for name in names}
        hits["array-roles"][VERSIONS[0]].remove(1)
        hits["histogram-keys"][VERSIONS[-1]].remove(2)
        for i, site in enumerate(self.plan["sites"][:4]):
            for target in site["targets"].values():
                target["path"] = "AnnotationInstance.kt"
            site["method"] = "getter" if i < 3 else "jvmAnnotationValue"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:4]], [
            ["array-roles", "suite", "histogram-keys"], ["histogram-keys", "suite", "spelling"],
            ["array-roles", "suite", "spelling"], ["array-roles", "suite", "spelling"],
        ])

    def test_scalar_annotation_text_requires_a_paired_consumer(self):
        names = ["array-roles", "spelling", "integral-text", "suite"]
        hits = {name: {v: [0, 1] for v in VERSIONS} for name in names}
        hits["integral-text"][VERSIONS[-1]].remove(1)
        for site in self.plan["sites"][:2]:
            for target in site["targets"].values():
                target["path"] = "AnnotationLiterals.kt"
            site["method"] = "render"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:2]],
                         [["integral-text", "suite", "spelling"], ["spelling", "suite", "array-roles"]])

    def test_binary_default_restoration_prioritizes_an_untyped_array(self):
        names = ["binary-arrays", "binary-layout", "array-roles"]
        hits = {name: {v: [0, 1] for v in VERSIONS} for name in names}
        hits["binary-layout"][VERSIONS[-1]].remove(1)
        for site in self.plan["sites"][:2]:
            for target in site["targets"].values():
                target["path"] = "BinaryAnnotationArrays.kt"
            site["method"] = "restore"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=1)
        self.assertEqual([row["planned"] for row in table[:2]], [["binary-layout"], ["binary-arrays"]])

    def test_bridge_selection_checks_revocation_only_when_both_versions_exercise_it(self):
        names = ["related-indexed", "revoked-defaults", "migration", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["revoked-defaults"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["getNeedsBridge", "getNeedsBridge", "resolve"]):
            for target in site["targets"].values():
                target["path"] = "ReflectionResolver.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["revoked-defaults", "suite"], ["related-indexed", "suite"], ["migration", "suite"],
        ])

    def test_classifier_projection_complements_resolution_inputs_only_when_paired(self):
        names = ["dispatch", "projected-keys", "related-indexed", "migration", "suite", "class-queries"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["projected-keys"][VERSIONS[-1]].remove(1)
        hits["class-queries"][VERSIONS[0]].remove(2)
        for site in self.plan["sites"][:3]:
            for target in site["targets"].values():
                target["path"] = "ReflectionResolver.kt"
            site["method"] = "resolve"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=4)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["migration", "suite", "class-queries", "projected-keys"],
            ["migration", "suite", "class-queries", "related-indexed"],
            ["migration", "suite", "projected-keys", "related-indexed"],
        ])

    def test_resolution_diagnostics_can_be_checked_with_full_installed(self):
        names = ["related-indexed", "migration", "suite"]
        hits = {name: {v: [0] for v in VERSIONS} for name in names}
        site = self.plan["sites"][0]
        for target in site["targets"].values():
            target["path"] = "ReflectionResolver.kt"
        site["method"] = "resolve"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
        self.assertEqual(table[0]["planned"], ["migration", "suite"])

    def test_typed_getter_calls_and_class_queries_require_paired_reach(self):
        names = ["dispatch", "owned", "dispatch-views", "product", "suite"]
        hits = {name: {v: [0, 1, 2, 3] for v in VERSIONS} for name in names}
        hits["dispatch-views"][VERSIONS[-1]].remove(2)
        for site, method in zip(self.plan["sites"], ["recognize", "classQuery", "recognize", "surface"]):
            for target in site["targets"].values():
                target["path"] = "OperationRegistry.kt" if method == "classQuery" else "ReflectionRecognizer.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:4]],
                         [["dispatch-views", "suite", "owned"], ["dispatch-views", "suite", "dispatch"],
                          ["owned", "suite", "dispatch"], ["product", "suite", "owned"]])

    def test_surface_checks_distinguish_same_named_properties_with_full_available(self):
        names = ["dispatch", "owned", "product", "suite"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["product"][VERSIONS[-1]].remove(1)
        for site, method in zip(self.plan["sites"], ["surface", "surface", "recognize"]):
            for target in site["targets"].values():
                target["path"] = "ReflectionRecognizer.kt"
            site["method"] = method
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]],
                         [["product", "suite", "owned"], ["owned", "suite", "dispatch"], ["owned", "suite", "dispatch"]])

    def test_header_history_compares_a_stale_annotation_read_to_a_clean_rebuild(self):
        names = ["header-history", "retention-history", "suite", "java-history"]
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        hits["header-history"][VERSIONS[-1]].remove(1)
        hits["retention-history"][VERSIONS[-1]].remove(2)
        for site in self.plan["sites"][:3]:
            for target in site["targets"].values():
                target["path"] = "AnnotationAccess.kt"
            site["method"] = "record$lambda$0"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=3)
        self.assertEqual([row["planned"] for row in table[:3]], [
            ["retention-history", "suite", "header-history"], ["retention-history", "suite", "java-history"],
            ["header-history", "suite", "java-history"],
        ])

    def test_recognition_can_observe_false_positives_on_application_symbols(self):
        names = ["dispatch", "owned", "suite"]
        hits = {name: {v: [0] for v in VERSIONS} for name in names}
        site = self.plan["sites"][0]
        for target in site["targets"].values():
            target["path"] = "ReflectionRecognizer.kt"
        site["method"] = "surface"
        table = route(self.plan, hits, self.previous, names, shards=1, hybrid=2)
        self.assertEqual(table[0]["planned"], ["owned", "suite"])

    def test_pilot_uses_the_same_neighboring_coverage_as_full_selection(self):
        names = ["enums", "selectors"]
        reach = {"enums": {v: [1] for v in VERSIONS}, "selectors": {v: [0, 1, 2] for v in VERSIONS}}
        def request(**extra):
            return route(self.plan, reach, self.previous, names, shards=1, hybrid=1, **extra)
        self.assertEqual(request()[1]["planned"], ["selectors"])
        self.assertEqual(request(pilot_sites=["b"])[1]["planned"], request()[1]["planned"])

    def test_jvm_alias_covers_all_focused_inputs_exactly_once(self):
        from compiler_profile_control import expand_profiles
        from compiler_profile_grade import REQUIRED
        self.assertEqual(expand_profiles(["jvm", "suite"]), [*sorted(REQUIRED), "suite"])
        for request in ([], ["jvm", "lite"], ["jvm", "jvm"], ["unknown"]):
            with self.assertRaises(ValueError):
                expand_profiles(request)

    def test_pilot_targets_are_distinct_reached_ids_in_the_current_plan(self):
        result = self.assign(hybrid=2, pilot_sites=["b", "c"])
        self.assertEqual([row["id"] for row in result if row["planned"]], ["b", "c"])
        self.assertEqual(len(result), 5)
        for request in ([], ["d"], ["b", "b"], ["b", "unknown"]):
            with self.assertRaises(ValueError):
                self.assign(hybrid=2, pilot_sites=request)
        with self.assertRaises(ValueError):
            self.assign(max_sites=2, pilot_sites=["b", "c"])

    def test_bad_routing_inputs_do_not_silently_drop_work(self):
        for args in (dict(shards=0), dict(shards=5), dict(max_sites=0), dict(per_site=False),
                     dict(per_site=0), dict(max_sites=1)):
            with self.subTest(args=args), self.assertRaises(ValueError):
                self.assign(**args)
        for profiles in (["enums"], self.profiles + ["enums"], [*self.profiles, "unknown"]):
            with self.assertRaises(ValueError):
                route(self.plan, self.reach, self.previous, profiles, shards=1)


if __name__ == "__main__":
    unittest.main()
