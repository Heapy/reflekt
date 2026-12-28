from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch
from zipfile import ZipFile

import compiler_mutation.plan as campaign


class CompilerSourcesTest(TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.jar = self.root / "compiler.jar"
        self.common = self.root / "compiler/src/commonMain/kotlin"
        self.model = self.common / "domain/Local.kt"
        self.model.parent.mkdir(parents=True)
        self.model.write_text("package elsewhere.model\nfun local() = true\n")
        self.extra = self.root / "shared/io/heapy/reflekt/plugin/Shared.kt"
        self.extra.parent.mkdir(parents=True)
        self.extra.write_text("package io.heapy.reflekt.plugin\nfun shared() = true\n")
        constants = self.root / "compiler/shared/io/heapy/Flags.kt"
        constants.parent.mkdir(parents=True)
        constants.write_text("package io.heapy\nconst val FLAG = true\n")
        self.classes, self.methods, self.sites = [], [], []
        with ZipFile(self.jar, "w") as archive:
            archive.writestr("META-INF/kotlin/plugin/io.heapy.reflekt/dependencies/Other.class", b"fixture")
            for v in campaign.VERSIONS:
                for owner, source in [("elsewhere/model/LocalKt", "Local.kt"),
                                      ("io/heapy/reflekt/plugin/SharedKt", "Shared.kt"),
                                      ("io/heapy/FlagsKt", "Flags.kt")]:
                    archive.writestr(f"{campaign.PREFIX}{v}/{owner}.class", b"fixture")
                    self.classes.append(f"{v}\t{owner}\t{source}\t\t{int(source != 'Flags.kt')}")
                    if source != "Flags.kt":
                        prefix = f"{v}\t{owner}\tprobe\t()Z\tbody\t{source}"
                        self.methods.append(prefix + "\t1")
                        self.sites.append(prefix + "\tboolean-return\t2\t172\t1")

    def snapshot(self):
        for name, rows in (("classes", self.classes), ("methods", self.methods), ("sites", self.sites)):
            (self.root / (name + ".tsv")).write_text("".join(row + "\n" for row in rows))
        with patch.object(campaign, "ROOT", self.root):
            return campaign.plan(self.jar, self.root, "full", [])

    def test_source_roots_determine_the_population_even_when_package_and_directory_differ(self):
        result = self.snapshot()
        self.assertEqual(result["schema"], 2)
        self.assertEqual(len(result["selected"]), 1)
        self.assertEqual(len(result["methods"]), 2)
        self.assertEqual({s["owner"] for s in result["sites"]}, {"elsewhere/model/LocalKt"})
        self.assertEqual(set(result["inputs"]), {
            "compiler/src/commonMain/kotlin/domain/Local.kt",
            "compiler/shared/io/heapy/Flags.kt",
            "shared/io/heapy/reflekt/plugin/Shared.kt",
        })
        campaign.write_source_tables(self.root, result)
        rows = (self.root / "shared.tsv").read_text().splitlines()
        self.assertEqual(len(rows), 5)
        for version in campaign.VERSIONS:
            self.assertIn(f"{version}\tcompiler/shared/io/heapy/Flags.kt\t1\t0\t0\t0", rows)
            self.assertIn(f"{version}\tshared/io/heapy/reflekt/plugin/Shared.kt\t1\t1\t1\t1", rows)

    def test_direct_classification_of_the_project_emitter(self):
        owner = "io/heapy/reflekt/model/ClassEmissionKt"
        lines = [f"{v}\t{owner}\tgetStored\t()Z\tbody\tClassEmission.kt\tboolean-return\t48\t172\t13\n"
                 for v in campaign.VERSIONS]
        (self.root / "sites.tsv").write_text("".join(lines))
        site, = campaign.inventory(self.root)
        self.assertEqual(site["area"], "model")
        for target in site["targets"].values():
            self.assertEqual(target["path"], "compiler/src/commonMain/kotlin/io/heapy/reflekt/model/ClassEmission.kt")

    def test_an_owner_does_not_disappear_when_the_entire_method_table_is_filtered(self):
        for lines in (self.methods, self.sites):
            lines[:] = [row for row in lines if "Local" not in row]
        with self.assertRaisesRegex(ValueError, "methods"):
            self.snapshot()

    def test_a_filter_silently_dropping_an_owner_is_detected_before_selection(self):
        for lines in (self.classes, self.methods, self.sites):
            lines[:] = [row for row in lines if "Local" not in row]
        with self.assertRaisesRegex(ValueError, "payload"):
            self.snapshot()

    def test_the_same_file_identity_in_two_roots_is_ambiguous(self):
        collision = self.root / "shared/Local.kt"
        collision.write_text(self.model.read_text())
        with self.assertRaisesRegex(ValueError, "Ambiguous"):
            self.snapshot()

    def test_missing_source_and_omitted_shared_site_do_not_disappear(self):
        self.model.rename(self.root / "Local.kt")
        with self.assertRaises(ValueError):
            self.snapshot()
        (self.root / "Local.kt").rename(self.model)
        self.sites.pop(1)
        with self.assertRaisesRegex(ValueError, "instructions"):
            self.snapshot()

    def test_a_shared_source_edit_invalidates_the_plan_without_changing_the_selected_ids(self):
        before = self.snapshot()
        self.extra.write_text(self.extra.read_text().replace("true", "false"))
        after = self.snapshot()
        self.assertEqual(before["selected"], after["selected"])
        self.assertNotEqual(campaign.digest(before), campaign.digest(after))

    def test_both_target_sources_must_be_accounted_for(self):
        self.classes.pop()
        with self.assertRaisesRegex(ValueError, "payload"):
            self.snapshot()

    def test_duplicate_class_and_unresolved_file_are_rejected(self):
        self.classes.append(self.classes[0])
        with self.assertRaises(ValueError):
            self.snapshot()
        self.classes.pop()
        self.classes[0] = self.classes[0].replace("Local.kt", "Unknown.kt")
        with self.assertRaises(ValueError):
            self.snapshot()

    def test_source_rows_follow_class_ownership_even_when_the_package_is_unchanged(self):
        before = self.snapshot()
        (self.common / self.extra.name).write_text(self.extra.read_text())
        self.extra.unlink()
        after = self.snapshot()
        self.assertEqual(len(before["selected"]), 1)
        self.assertEqual(len(after["selected"]), 2)
        self.assertLess(set(before["selected"]), set(after["selected"]))
        self.assertEqual({row["source"] for row in after["shared"]}, {"compiler/shared/io/heapy/Flags.kt"})

    def test_a_repeated_instruction_cannot_replace_a_second_candidate(self):
        for i in (0, 2):
            self.methods[i] = self.methods[i][:-1] + "2"
            self.sites.append(self.sites[i])
        with self.assertRaisesRegex(ValueError, "Repeated instruction"):
            self.snapshot()

    def test_versioned_source_tables_are_derived_from_the_frozen_plan(self):
        from compiler_observability import write_map
        plan = self.snapshot()
        reach = {"sample": {v: [0] for v in campaign.VERSIONS}}
        write_map(self.root, plan, reach)
        for key in ("sources", "shared"):
            lines = (self.root / (key + ".tsv")).read_text().splitlines()
            self.assertEqual(len(lines), 1 + len(plan[key]))
        with TemporaryDirectory() as restored:
            campaign.write_source_tables(Path(restored), {"schema": 1})
            self.assertEqual(list(Path(restored).iterdir()), [])
            with self.assertRaisesRegex(ValueError, "format"):
                campaign.write_source_tables(Path(restored), {"schema": 3})

    def test_foreign_payload_is_not_assumed_to_be_a_dependency_by_package_name(self):
        with ZipFile(self.jar, "a") as archive:
            for v in campaign.VERSIONS:
                archive.writestr(f"{campaign.PREFIX}{v}/org/jetbrains/kotlin/CompilerKt.class", b"fixture")
                self.classes.append(f"{v}\torg/jetbrains/kotlin/CompilerKt\tCompiler.kt\t\t0")
        with self.assertRaisesRegex(ValueError, "Missing production source"):
            self.snapshot()
        (self.common / "Compiler.kt").write_text("package org.jetbrains.kotlin\nobject Compiler\n")
        rows = self.snapshot()["sources"]
        self.assertEqual(sum(r["classes"] for r in rows), 4)

    def test_inlined_library_wrappers_do_not_gain_unverified_source_locations(self):
        outer = "elsewhere/model/LocalKt"
        wrapper = outer + "$$inlined$filter$1"
        with ZipFile(self.jar, "a") as archive:
            for v in campaign.VERSIONS:
                archive.writestr(f"{campaign.PREFIX}{v}/{wrapper}.class", b"fixture")
                self.classes.append(f"{v}\t{wrapper}\t_Sequences.kt\t{outer}\t1")
                self.methods.append(f"{v}\t{wrapper}\ttest\t()Z\tbody\t_Sequences.kt\t0")
        before = self.snapshot()
        self.assertEqual(len(before["methods"]), 4)
        self.assertEqual(sum(r["classes"] for r in before["sources"]), 4)
        for i in (-1, -2):
            self.methods[i] = self.methods[i][:-1] + "1"
            self.sites.append(self.methods[i][:-1] + "boolean-return\t2\t172\t1")
        with self.assertRaisesRegex(ValueError, "Missing production source"):
            self.snapshot()
