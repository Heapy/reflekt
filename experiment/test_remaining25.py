import copy,sys,unittest
from pathlib import Path
sys.path.insert(0,str(Path(__file__).parent.resolve()))
import remaining25 as audit

class Selector(unittest.TestCase):
    def setUp(self):
        names=["catalog","suite","portable"]
        self.row=dict(id="x",slot=1,credit=None,paired=names,planned=names[:2],
                      observations={n:{"status":"survived"} for n in names[:2]})
    def test_selects_each_ordinary_open_observation_exactly_once(self):
        self.assertEqual(audit.select([self.row],set()),[("x","portable")])
        self.assertEqual(audit.select([self.row],{"x"}),[])
        for key,value in [("credit",{"profile":"catalog"}),("paired",["suite","catalog"]),
                          ("paired",["suite","catalog","portable","private-table"])]:
            self.assertEqual(audit.select([{**self.row,key:value}],set()),[])
    def test_unknown_or_ambiguous_evidence_is_not_a_qualification(self):
        for status in ("version_disagreement","harness_error","report_error","timed_out","not-an-outcome"):
            row=copy.deepcopy(self.row)
            row["observations"]["catalog"]["status"]=status
            self.assertEqual(audit.select([row],set()),[])
    def test_duplicate_and_ambiguous_sources_are_rejected(self):
        for data in [[self.row,self.row],[{**self.row,"paired":["catalog","suite","portable","portable"]}],
                     [{**self.row,"paired":["catalog","portable"]}]]:
            with self.assertRaises(ValueError):audit.select(data,set())
    def test_unstable_execution_does_not_reduce_the_remaining_upper_bound(self):
        original={"x":self.row}
        observations={"x":{"portable":{"status":"timed_out"}}}
        candidate={**self.row,"planned":["portable"]}
        result=audit.classify([candidate],original,observations,set())
        self.assertEqual(result["x"]["conclusion"],"unresolved")
        observations["x"]["portable"]["status"]="compiler_error"
        self.assertEqual(audit.classify([candidate],original,observations,set())["x"]["conclusion"],"exhausted")
        self.assertEqual(audit.classify([candidate],original,observations,{"x"})["x"]["conclusion"],"unresolved")
    def test_old_profile_cannot_be_substituted_for_the_remaining_input(self):
        old={"x":self.row}
        bad={**self.row,"planned":["catalog"]}
        with self.assertRaisesRegex(ValueError,"remaining"):
            audit.classify([bad],old,{"x":{"catalog":{"status":"survived"}}},set())
    def test_neither_a_missing_nor_an_extra_id_is_accepted(self):
        row={**self.row,"planned":["portable"]}
        for observed in ({},{"x":{"portable":{"status":"survived"}},"other":{}}):
            with self.assertRaisesRegex(ValueError,"membership"):
                audit.classify([row],{"x":self.row},observed,set())

if __name__=="__main__":unittest.main()
