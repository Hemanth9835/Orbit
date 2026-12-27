import unittest

from orbit_stt import candidates, errors, event, memory_sample, report, score, top_sample, words


class SpeechBenchmarkTest(unittest.TestCase):
    def test_isolated_gallery_routing(self):
        for kind in ("null", "MEDIA_SEARCH", "DAILY_BRIEFING"):
            row = event(f"1700000001.100 234 216 D OrbitEval: VOICE_ROUTE | kind={kind} | dryRun=true")
            self.assertEqual({"tag": "VOICE_ROUTE", "kind": kind, "dryRun": "true"}, row)

    def test_word_edits(self):
        self.assertEqual((1, 0, 0), errors("Train at six.", "train at seven"))
        self.assertEqual((0, 1, 0), errors("I am ready", "I ready"))
        self.assertEqual((0, 0, 1), errors("I'm ready", "im ready now"))
        self.assertEqual(["कल", "मीटिंग"], words("कल मीटिंग!"))

    def test_corpus_weighted_with_misses_and_no_telemetry(self):
        rows = [dict(reference="a b c", visible="a b c"), dict(reference="d", visible=""),
                dict(reference="missing", visible=None)]
        self.assertEqual(25, score(rows, "visible")["wer_pct"])
        self.assertEqual(2, score(rows, "visible")["n"])
        self.assertIsNone(score(rows, "picked"))

    def test_live_pipeline(self):
        raw = event('1700000001.100 234 216 D OrbitEval: LIVE_RESCORE | reason=multi | zip="hi" | whisper="hi Ann" | picked="hi Ann" | whisperMs=154ms')
        fix = event('D OrbitEval: VOICE_FIX | surface=ORB | raw="hi Ann" | beams=2 | fixed="hi Anne"')
        row, = candidates([raw, fix])
        self.assertEqual("hi Anne", row["fixed"])
        self.assertEqual("154ms", raw["whisperMs"])
        summary = report([dict(row, reference="hi Ann", samples=[], visible="hi Anne"),
                          dict(reference="hello", zip="hello", visible="hello", samples=[])])
        self.assertEqual(50, summary["paired_rescores"]["zip"]["wer_pct"])
        self.assertEqual(0, summary["paired_rescores"]["whisper"]["wer_pct"])
        self.assertEqual(1, summary["paired_rescores"]["zip"]["n"])

    def test_alternate_engines_and_filter(self):
        self.assertIsNone(event("D OrbitEval: CALL_FAST_PATH | input=private"))
        self.assertIsNone(event("D AnotherApp: LIVE_TURN | final=ignored"))
        items = candidates([event("D OrbitEval: ASR_N_BEST | conf=na | beams=first || second"),
                            event('D OrbitEval: WHISPER_FINAL | decode=233ms | text="other"'),
                            event('D OrbitEval: LIVE_TURN | eot=smart | final=""')])
        self.assertEqual(["first", "other", ""], [r["picked"] for r in items])
        self.assertEqual([], candidates([event("D OrbitEval: ASR_OK | beams=1")]))

    def test_android_stats(self):
        cols = []
        top_sample("PID USER RES %CPU ARGS", cols, "212")
        self.assertEqual({"cpu_pct": 153.7}, top_sample("212 app 71M 153.7 orbit", cols, "212"))
        self.assertIsNone(top_sample("231 app 71M 1 other", cols, "212"))
        top_sample("PID USER RES S[%CPU] %MEM ARGS", cols, "212")
        self.assertEqual({"cpu_pct": 181.0}, top_sample("212 app 71M S 181 1.4 orbit", cols, "212"))
        self.assertEqual({"pss_mib": 3}, memory_sample(" TOTAL PSS: 3072 TOTAL RSS: 4096"))
        self.assertEqual({"pss_mib": 2}, memory_sample(" TOTAL  2048  41"))
        self.assertIsNone(memory_sample("Permission denied"))
