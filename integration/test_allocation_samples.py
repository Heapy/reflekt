from copy import deepcopy
import unittest

from benchmark import JAVA
from compare_budgets import allocation_rows, read_allocations


class AllocationEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.revisions = {}
        self.raw = dict(settings=[262144, 8, 6], profile="standard", java="jdk", platform="host",
                        jvmArgs=JAVA[1:], revisions={}, classpaths={"api": {"reflekt": {}}}, results=[])
        self.gc = dict(before=5.93e-6 * 10, after=5.93e-6 * 10.3)
        self.key = ("api", "reflekt", "read")
        pair = dict(suite="api", engine="reflekt", operation="read", gc=self.gc, forks={})
        self.raw["results"].append(pair)
        for side in self.gc:
            cp = [{"name": "app"}, {"name": "stdlib"}, {"name": "reflekt-core", "sha256": side}]
            identity = dict(revision=side, published={"jar": side}, dirty=False, classpathProtocol=1)
            self.revisions[side] = dict(platform="host", java="jdk", identity=identity,
                                        allocationInputs={self.key: (cp, self.gc[side])})
            self.raw["revisions"][side] = deepcopy(identity)
            self.raw["classpaths"]["api"]["reflekt"][side] = deepcopy(cp)
            pair["forks"][side] = [
                dict(controlCount=4096, zeroBytes=0, positiveBytes=327680, operations=262144, bytes=[0]*6)
                for _ in range(3)
            ]

    def read(self, record):
        return read_allocations(record, self.revisions, "standard")

    def test_constant_gc_background_is_visible_but_distinct_from_caller_allocations(self):
        def rows():
            trials = self.read(self.raw)
            return allocation_rows(self.key, [self.gc["before"]]*3, [self.gc["after"]]*3,
                                   "standard", True, trials)
        thread, process = rows()
        self.assertEqual((0, 0, "met"), (thread["before"], thread["after"], thread["verdict"]))
        self.assertEqual("missed", process["verdict"])
        for f in self.raw["results"][0]["forks"]["after"]:
            f["bytes"] = [16 * f["operations"]] * 6
        thread, process = rows()
        self.assertEqual((0, 16, "missed"), (thread["before"], thread["after"], thread["verdict"]))
        for f in self.raw["results"][0]["forks"]["after"]:
            f["bytes"] = [1] + [0] * 5
        self.assertEqual("missed", rows()[0]["verdict"])

    def test_mismatched_summary_cannot_replace_the_invoking_threads_evidence(self):
        for mutation in (
            lambda x: x.update(profile="quick"), lambda x: x.update(java="different"),
            lambda x: x.update(jvmArgs=[]), lambda x: x.update(settings=[262144, 1, 6]),
            lambda x: x["revisions"]["before"].update(revision="substitution"),
            lambda x: x["classpaths"]["api"]["reflekt"]["after"].reverse(),
            lambda x: x["results"].clear(), lambda x: x["results"].append(x["results"][0]),
            lambda x: x["results"][0].update(engine="reflektFull"),
            lambda x: x["results"][0]["gc"].update(after=0),
            lambda x: x["results"][0]["forks"]["after"].pop(),
            lambda x: x["results"][0]["forks"]["after"][0].update(operations=1),
            lambda x: x["results"][0]["forks"]["after"][0].update(zeroBytes=1),
            lambda x: x["results"][0]["forks"]["after"][0].update(bytes=[0]*5),
            lambda x: x["results"][0]["forks"]["before"][0].update(bytes=[0.1]*6),
        ):
            record = deepcopy(self.raw)
            mutation(record)
            with self.subTest(line=mutation.__code__.co_firstlineno), self.assertRaises(ValueError):
                self.read(record)
