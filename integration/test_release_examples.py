import unittest

from release.examples import verify_report


REPORT = "> Task :report:compileKotlin\n"
OTHER = "> Task :selected:compileKotlin\n"
TOTAL = ("i: Reflekt compilation report: calls=3 constants=0 direct=0 standard=1 indexed=2 "
         "fallback=0 unsupported=0 supportedCoverage=100.0%\n")


class ReleaseReportTest(unittest.TestCase):
    def test_worker_resumes_report_task_after_another_project(self):
        setup = REPORT + "The input changes require a full rebuild\n"
        verify_report(setup + OTHER + TOTAL + REPORT + TOTAL)
        verify_report(REPORT + TOTAL + OTHER + TOTAL + setup)

    def test_only_one_complete_report_from_the_sample_is_valid(self):
        for output in (OTHER + TOTAL, REPORT + OTHER + TOTAL,
                       REPORT + TOTAL + OTHER + REPORT + TOTAL,
                       REPORT + TOTAL.replace("calls=3", "calls=4"),
                       REPORT + TOTAL.replace("100.0%", "66.7%")):
            with self.subTest(output=output), self.assertRaises(AssertionError):
                verify_report(output)
