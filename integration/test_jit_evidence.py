import unittest
from xml.etree import ElementTree as ET

from jit_evidence import CALLER, body_dispatch, decisions, paired_profiles, process_log
from receiver_order import verify_order


def profile(many, *, scalar=False):
    root = ET.fromstring("""
    <hotspot_log><nmethod compile_id="7" method="perf.PairRoute invoke (II)I" compiler="c2" level="4"/>
    <task compile_id="7" method="perf.PairRoute invoke (II)I">
    <parse method="0"><bc code="185" bci="34"/><call method="1"/><call method="2"/><inline_success/>
    <parse method="2"><bc code="182" bci="9"/><call method="3"/><inline_success/>
    <parse method="3"><bc code="185" bci="18"/>
    <call method="4" virtual="1" receiver="5" count="512" receiver_count="512"/>
    </parse></parse></parse><task_done success="1"/></task><hotspot_log_done/></hotspot_log>""")
    task = root.find("task")
    ET.SubElement(task, "klass", id="8", name="java.lang.Object")
    for i, method in enumerate(["perf.PairRoute.invoke", "kotlin.reflect.KCallable.call",
                                "io.heapy.reflekt.invocation.GeneratedFunction.call",
                                "io.heapy.reflekt.invocation.GeneratedFunction.invoke$core",
                                "kotlin.jvm.functions.Function1.invoke",
                                "perf.ReflektIndex_ab$$Lambda$1.invoke", "perf.ReflektIndex_cd$$Lambda$2.invoke",
                                "perf.Handler0.combine"]):
        owner, _, name = method.rpartition(".")
        ET.SubElement(task, "klass", id=str(i), name=owner)
        target = ET.SubElement(task, "method", id=str(i), name=name, holder=str(i))
        if i in (4, 5, 6):
            target.set("return", "8")
            target.set("arguments", "8 8 8" if scalar else "8")
            if scalar:
                target.set("name", "invokeTriple")
    if scalar:
        task.find("klass[@id='4']").set("name", "io.heapy.reflekt.invocation.TripleInvoker")
    site = task.find(".//parse[@method='3']")
    if many:
        site.find("call").attrib.update(receiver_count="16", receiver2="6", receiver2_count="16")
        ET.SubElement(site, "inline_fail", reason="virtual call")
        ET.SubElement(site, "virtual_call", bci="18")
    else:
        ET.SubElement(site, "call", method="5")
        ET.SubElement(site, "inline_success")
        site.append(ET.fromstring("""<parse method="5"><bc code="182" bci="58"/>
            <call method="7"/><inline_success/><parse method="7"/></parse>"""))
    return root


def rejected_pair():
    root = profile(True)
    root.insert(1, ET.Element("nmethod", compile_id="8", method=CALLER, compiler="c2", level="4"))
    task = ET.fromstring("""
    <task compile_id="8">
      <type id="1" name="int"/>
      <klass id="2" name="perf.Receivers"/>
      <klass id="3" name="perf.Receivers$Shared"/>
      <method id="4" holder="2" name="invokePair" return="1" arguments="3"/>
      <parse method="4">
        <bc code="182" bci="31"/>
        <klass id="5" name="perf.PairRoute"/>
        <method id="6" holder="5" name="invoke" return="1" arguments="1 1" compiler="c2" level="4" compile_id="7"/>
        <call method="6" count="5119" inline="1"/>
        <inline_fail reason="already compiled into a big method"/>
        <predicted_call bci="31" klass="5" exact="0"/>
        <uncommon_trap bci="31" reason="null_check" action="maybe_recompile"/>
        <direct_call bci="31"/>
        <parse_done/>
      </parse>
      <task_done success="1"/>
    </task>""")
    task.set("method", CALLER)
    root.insert(-1, task)
    return root


class InliningTest(unittest.TestCase):
    def test_setup_alone_cannot_prove_rotation_or_wraparound(self):
        digest = "d" * 64
        outputs = [f"{2217+i} {2234+i} {2234+i} {2234+i}" for i in range(256)]
        full = " ".join(outputs)
        capped = " ".join(outputs[:32] * 8)
        jars = [dict(name="api-benchmarks.jar", sha256=digest), dict(sha256="b" * 64)]
        good = f"{digest} {jars[1]['sha256']}\n1 {outputs[0]} {outputs[0]}\n256 {full} {full}\n"
        verify_order(good, jars, [1, 256])
        for bad in (good.replace(full, capped), good.replace("2234 2234", "2234 2235", 1), good.replace(digest, "e" * 64),
                    good.replace("b" * 64, "c" * 64), good.removesuffix(full + "\n")):
            with self.assertRaises(ValueError):
                verify_order(bad, jars, [1, 256])

    def test_requires_matching_c2_decision_and_receiver_profile(self):
        for count, mode in ((1, "inline"), (32, "virtual")):
            root = profile(count > 1)
            self.assertEqual(mode, decisions(root, "reflekt", count, False)["target"])
            with self.assertRaises(ValueError):
                decisions(root, "reflekt", 32 if count == 1 else 1, False)
        for tag, key, value in [("nmethod", "compiler", "c1"), ("task_done", "success", "0"),
                                ("task", "compile_id", "8"), ("virtual_call", "bci", "19"),
                                ("method[@id='3']", "name", "toString"),
                                ("klass[@id='6']", "name", "perf.ReflektIndex_ab$$Lambda$2"),
                                ("call[@receiver]", "receiver2", "5"), ("inline_fail", "reason", "too big")]:
            root = profile(True)
            root.find(".//" + tag).set(key, value)
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                decisions(root, "reflekt", 32, False)
        root = profile(True)
        root.find(".//parse[@method='3']").insert(2, ET.Element("call", method="7"))
        with self.assertRaises(ValueError):
            decisions(root, "reflekt", 32, False)

    def test_scalar_dispatch_needs_the_exact_generated_entry_and_receiver_profile(self):
        for count, mode in ((1, "inline"), (32, "virtual")):
            row = decisions(profile(count > 1, scalar=True), "reflekt", count, False)
            self.assertEqual(row["target"], mode)
            self.assertEqual(row["sites"][0]["entry"], "invokeTriple")
            self.assertEqual(body_dispatch(row), f"{mode} invokeTriple@18")
        for count, tag, key, value in [
                (32, "klass[@id='4']", "name", "perf.TripleInvoker"),
                (32, "method[@id='4']", "arguments", "8 8"),
                (32, "method[@id='4']", "return", "6"),
                (32, "call[@receiver]", "receiver2_count", "496"),
                (1, "method[@id='5']", "name", "invoke"),
                (1, "method[@id='5']", "arguments", "8 8 6"),
                (1, "method[@id='7']", "name", "other")]:
            root = profile(count > 1, scalar=True)
            root.find(".//" + tag).set(key, value)
            with self.subTest(tag=tag, key=key), self.assertRaises(ValueError):
                decisions(root, "reflekt", count, False)

    def test_rejected_pair_keeps_the_standalone_body_out_of_the_caller(self):
        root = rejected_pair()
        dynamic = set()
        caller = decisions(root, "reflekt", 32, False, caller=True, dynamic=dynamic)
        self.assertEqual(dynamic, set())
        self.assertEqual(caller["compileId"], 8)
        self.assertEqual(caller["pairRefusal"], dict(bci=31, reason="already compiled into a big method",
                                                    samples=5119, calleeCompileId=7))
        self.assertIsNone(caller["target"])
        self.assertIsNone(caller["apiBci"])
        self.assertEqual(caller["sites"], [])
        self.assertEqual(decisions(root, "reflekt", 32, False)["target"], "virtual")

    def test_confirmed_refusal_still_requires_two_live_compilations_and_a_complete_standalone_profile(self):
        caller, standalone = paired_profiles(rejected_pair(), "reflekt", 32, False, set())
        self.assertEqual((caller["target"], standalone["target"]), (None, "virtual"))
        for version in ("7", "8"):
            root = rejected_pair()
            root.insert(-1, ET.Element("make_not_entrant", compile_id=version))
            with self.subTest(version=version), self.assertRaisesRegex(ValueError, "No live C2"):
                paired_profiles(root, "reflekt", 32, False, set())
        root = rejected_pair()
        root.find(".//virtual_call").set("bci", "19")
        with self.assertRaisesRegex(ValueError, "No residual megamorphic call"):
            paired_profiles(root, "reflekt", 32, False, set())

    def test_refusal_needs_one_executed_direct_call_to_the_exact_compiled_signature(self):
        changes = [("bc", "code", "185"), ("bc", "bci", "21"), ("call", "count", "0"), ("call", "method", "4"),
                   ("call", "inline", "0"), ("call", "virtual", "1"), ("inline_fail", "reason", ""),
                   ("inline_fail", "reason", "virtual call"),
                   ("method", "arguments", "1"), ("method", "return", "3"), ("method", "compile_id", "9"),
                   ("method", "compiler", "c1"), ("direct_call", "bci", "32"), ("predicted_call", "klass", "2")]
        for tag, key, value in changes:
            root = rejected_pair()
            root.find("task[@compile_id='8']/parse/" + tag).set(key, value)
            with self.subTest(tag=tag, key=key, value=value), self.assertRaises(ValueError):
                decisions(root, "reflekt", 32, False, caller=True)

    def test_ambiguous_failed_and_incomplete_inlining_records_are_never_observations(self):
        for kind in ("missing", "duplicate", "moved", "success", "late", "parsed", "virtual", "unfinished",
                     "different-bci", "foreign-parse", "early-prediction"):
            root = rejected_pair()
            task = root.find("task[@compile_id='8']")
            frame = task.find("parse")
            if kind == "missing":
                frame.remove(frame.find("inline_fail"))
            elif kind == "duplicate":
                frame.insert(5, ET.Element("call", method="6", count="5119"))
            elif kind == "moved":
                frame.insert(4, ET.Element("bc", code="182", bci="32"))
            elif kind == "success":
                frame.insert(5, ET.Element("inline_success"))
            elif kind == "late":
                ET.SubElement(task, "late_inline", method="6")
            elif kind == "parsed":
                ET.SubElement(task, "parse", method="6")
            elif kind == "virtual":
                frame.find("direct_call").tag = "virtual_call"
            elif kind == "unfinished":
                frame.remove(frame.find("parse_done"))
            elif kind == "foreign-parse":
                task.insert(-1, ET.Element("parse", method="4"))
            elif kind == "early-prediction":
                predicted = frame.find("predicted_call")
                frame.remove(predicted)
                frame.insert(1, predicted)
            else:
                frame.insert(5, ET.Element("bc", code="182", bci="33"))
            with self.subTest(kind=kind), self.assertRaises(ValueError):
                decisions(root, "reflekt", 32, False, caller=True)

    def test_standalone_pair_compilation_cannot_substitute_for_the_matrix_caller(self):
        root = profile(False)
        with self.assertRaises(ValueError):
            decisions(root, "reflekt", 1, False, caller=True)

    def test_every_body_dispatch_site_needs_its_own_decision(self):
        frame = profile(True)
        body = frame.find(".//parse[@method='3']")
        duplicate = ET.fromstring(ET.tostring(body))
        duplicate.find("bc").set("bci", "77")
        body.extend(duplicate)
        with self.assertRaises(ValueError):
            decisions(frame, "reflekt", 256, False)
        duplicate.find("virtual_call").set("bci", "77")
        self.assertEqual([18, 77], [s["bci"] for s in decisions(frame, "reflekt", 256, False)["sites"]])

    def test_incomplete_or_invalidated_compilation_is_not_evidence(self):
        root = profile(False)
        root.find(".//parse[@method='7']").set("method", "6")
        with self.assertRaises(ValueError):
            decisions(root, "reflekt", 1, False)
        root = profile(False)
        ET.SubElement(root, "make_not_entrant", compile_id="7")
        with self.assertRaises(ValueError):
            decisions(root, "reflekt", 1, False)

    def test_last_regular_compilation_must_be_one_live_successful_c2_task(self):
        for kind in ("duplicate", "downgrade", "reused-id", "failed", "deoptimized", "late", "trailing"):
            root = profile(False)
            if kind in ("duplicate", "downgrade", "reused-id"):
                extra = ET.fromstring(ET.tostring(root.find("nmethod")))
                if kind == "downgrade":
                    extra.attrib.update(compile_id="8", compiler="c1", level="3")
                elif kind == "reused-id":
                    extra.set("method", "perf.Other broken ()I")
                root.insert(1, extra)
            elif kind == "failed":
                ET.SubElement(root.find("task"), "task_done", success="0")
            elif kind == "deoptimized":
                root.insert(1, ET.Element("deoptimized", compile_id="7"))
            elif kind == "late":
                ET.SubElement(root, "hotspot_log_done")
            else:
                ET.SubElement(root, "tty")
            with self.subTest(kind=kind), self.assertRaises(ValueError):
                decisions(root, "reflekt", 1, False)

    def test_excludes_osr_and_does_not_fall_back_to_an_older_generation(self):
        root = profile(False)
        other = ET.fromstring(ET.tostring(root.find("nmethod")))
        other.attrib.update(compile_id="8", compile_kind="osr")
        root.insert(1, other)
        self.assertEqual(7, decisions(root, "reflekt", 1, False)["compileId"])
        other.attrib.pop("compile_kind")
        with self.assertRaises(ValueError):
            decisions(root, "reflekt", 1, False)

    def test_preserves_non_inlining_reason(self):
        root = profile(True)
        marker = root.find(".//parse[@method='2']/inline_success")
        marker.tag = "inline_fail"
        marker.set("reason", "unloaded signature classes")
        with self.assertRaisesRegex(ValueError, "unloaded signature classes"):
            decisions(root, "reflekt", 32, False)

    def test_process_identity_and_clean_shutdown_are_part_of_the_vm_receipt(self):
        from jit_evidence import vm_receipt
        xml = """<hotspot_log process="42" time_ms="1234">
            <vm_version><release>17.0.13+1</release><name>OpenJDK 64-Bit Server VM</name>
              <info>OpenJDK 64-Bit Server VM (17.0.13+1) for linux-amd64</info></vm_version>
            <vm_arguments><args>-Xbatch -XX:+LogCompilation</args>
              <command>perf.CallerWork task</command><properties>java.class.path=/correct
java.vm.version=17.0.13+1
java.home=/jdk
java.vm.name=OpenJDK 64-Bit Server VM
java.vm.specification.version=17
java.vm.vendor=Eclipse Adoptium</properties></vm_arguments>
            <tty><destroy_vm stamp="1.129"/><tty_done stamp="1.130"/></tty>
            <hotspot_log_done stamp="1.135"/></hotspot_log>"""

        def check(value):
            return vm_receipt(ET.fromstring(value), ["-Xbatch", "-XX:+LogCompilation"],
                              ["perf.CallerWork", "task"], "/correct")

        self.assertEqual(42, check(xml)["pid"])
        for src, dst in [("-Xbatch ", "-Xbatch -Xbatch "), ("-Xbatch ", "-Xbatch -javaagent:x "),
                         ("-Xbatch ", ""), ("<args>", "<args>fake</args><args>"),
                         ("task", "replacement"), ("=17\n", "=21\n"),
                         ("/correct", "/wrong"), ("/correct", "/correct\njava.class.path=/wrong"),
                         ("</tty>", "<writer/></tty>"), ('<tty_done stamp="1.130"/>', ""),
                         ("1.135", "1.112"), ("1.135", "NaN"), ('process="42"', 'process="0"')]:
            with self.subTest(src=src, change=dst), self.assertRaises(ValueError):
                check(xml.replace(src, dst))

    def test_one_jvm_and_origins_even_when_all_handlers_loaded(self):
        raw = """[42] Using G1
[42] perf.Receivers source: file:/app.jar
[42] perf.Handler0 source: file:/app.jar
[42] perf.Handler1 source: file:/app.jar
[42] perf.ReflektIndex_ab source: file:/app.jar
[42] GC(0) Pause Young (Normal)
[42] GC(0) Pause Young (Normal) 12M->3M(256M) 0.123ms
[42] Heap
[42]  garbage-first heap total 262144K, used 1K
[42]   class space used 1K
"""
        origins = {"perf.Receivers": "/app.jar"}
        name = "perf.ReflektIndex_ab$$Lambda$10/0x1234"
        event = f"[42] {name} source: perf.ReflektIndex_ab\n"
        self.assertEqual({"Young": 1}, process_log(event + raw, "42", origins, 1, dynamic={name}))
        for invalid in ("", event + event, event.replace("source: perf.ReflektIndex_ab", "source: other")):
            with self.subTest(load=invalid), self.assertRaises(ValueError):
                process_log(invalid + raw, "42", origins, 1, dynamic={name})
        self.assertEqual({"Young": 1}, process_log(raw, "42", origins, 1))
        with self.assertRaises(ValueError):
            process_log(raw, "42", origins, 1, ["perf.ReflektIndex_cd"])
        lines = raw.splitlines()
        lines[5], lines[6] = lines[6], lines[5]
        for bad in [raw.replace("42", "43", 1), raw.replace("GC(0)", "GC(2)", 1),
                    raw.replace("file:/app", "file:/alien", 1), raw.replace("ReflektIndex_ab", "Other"),
                    "[42] perf.Receivers source: file:/other.jar\n" + raw,
                    "[42] perf.Receivers source: shared objects file\n" + raw,
                    "[42] perf.ReflektIndex_cd source: __JVM_DefineClass__\n" + raw,
                    "[42] Heap\n" + raw, "\n".join(lines), raw.partition("Heap")[0]]:
            with self.subTest(log=bad), self.assertRaises(ValueError):
                process_log(bad, "42", origins, 1)
