"""Offline regression checks for the rule and measurement contracts."""
import unittest
from unittest.mock import patch

import bench
from memory_rules import Note, context, extract, profile, visible


def note(i, text, event=""):
    return Note("r" + str(i), 1, "2026-04-01", i, "本人", text, event)


class RuleTests(unittest.TestCase):
    def test_event_votes_and_counterevidence(self):
        notes = [note(i, "我选了游泳，觉得合适。", str(i)) for i in range(3)]
        notes += [note(4, "我选了游泳，觉得不合适。", "4")]
        candidate, = profile(notes)
        self.assertEqual((candidate.status, candidate.sign, len(candidate.evidence)), ("推断", 1, 4))
        notes.append(note(5, "我选了游泳，觉得不合适。", "0"))
        self.assertEqual(profile(notes)[0].status, "有冲突")

    def test_review_applies_to_event_and_source_version(self):
        books = bench.load("notebooks")
        ops = books["u1"][:4] + [["review", "a1", 1, "学习", "排除"]]
        self.assertEqual(profile(visible(ops, 5))[0].status, "弱候选")
        ops.append(["write","a1","2026-04-01","本人","e01","考试周我试了安静环境，觉得满意。"])
        notes = visible(ops, 6)
        self.assertEqual(notes[0].reviews, {})
        self.assertEqual(profile(notes)[0].status, "推断")
        self.assertNotIn("a1@1", {e.ref for p in profile(notes) for e in p.evidence})

    def test_guarded_clauses_and_offsets(self):
        for body in ["我喜欢游泳！？", "我不一定喜欢游泳。", "如果我喜欢游泳。", "朋友说「我喜欢游泳」。"]:
            self.assertFalse(extract(note(1, body)))
        n = note(1, "📚。周末我不喜欢线上会议。")
        e, = extract(n)
        self.assertEqual((e.start, e.end, n.text[e.start:e.end]), (2, 12, "周末我不喜欢线上会议"))

    def test_withdrawal_and_specificity(self):
        notes = [note(1, "我喜欢线上会议。"), note(2, "周末我不再喜欢线上会议。")]
        result, _ = context(notes, "周末会议怎么开？", "memory", 320)
        self.assertIn("撤回 周末", result)
        self.assertNotIn("自述 一般", result)
        self.assertNotIn("不喜欢线上", result)

    def test_hidden_versions_and_future_are_absent(self):
        books = bench.load("notebooks")
        before = visible(books["u3"], 5)
        after = visible(books["u3"], 8)
        for arm in bench.ARMS:
            early, _ = context(before, "材料", arm, 9999)
            late, _ = context(after, "材料", arm, 9999)
            self.assertNotIn("灰色收纳箱", early)
            self.assertNotIn("榆木柜", late)
            self.assertNotIn("灰色收纳箱", late)


class MeasurementTests(unittest.TestCase):
    def test_builds_are_gold_blind_and_within_budget(self):
        load_public = bench.load

        def only_public(name):
            self.assertIn(name, {"notebooks", "questions", "splits"})
            return load_public(name)

        with patch.object(bench, "load", only_public):
            rows = list(bench.builds(bench.ARMS, 120, 12, "front"))
        for row, _, _, size in rows:
            self.assertEqual(row["sha256"], bench.digest(row["messages"]))
            if row["arm"] != "full":
                self.assertLessEqual(size, 120)
        baseline = bench.diagnose(rows)["full"]
        self.assertEqual(baseline["evidence_complete"], baseline["answerable"])

    def test_score_requires_real_pairs_and_visible_support(self):
        # Two tiny hand-specified grading cases solely exercise arithmetic.
        gold = {"one":["任务","A",[["x@1"]]], "two":["任务","?",[]]}
        rows, predictions = [], []
        for arm in ("full", "memory"):
            for q in gold:
                shown = {"x@1"} if arm == "full" else set()
                r = {"id":q, "arm":arm, "sha256":arm+q}
                rows.append((r, q, shown, 0))
                choice = gold[q][1] if arm == "full" or q == "one" else "B"
                predictions.append(dict(r, refs=["x@1"] if q == "one" else [], choice=choice,
                                        input_tokens=10 if arm == "full" else 5, output_tokens=1, latency_ms=20))
        with patch.object(bench, "load", return_value=gold):
            result = bench.evaluate(rows, predictions)["memory"]
            self.assertEqual(result["correct_delta_pp_ci95"][0], -50)
            self.assertEqual(result["grounded_delta_pp_ci95"][0], -100)
            self.assertEqual(result["input_token_savings_pct"], 50)
            self.assertEqual(result["invalid_ref"], .5)
            for bad in (predictions[:-1], predictions + predictions[:1],
                        predictions[:-1] + [dict(predictions[-1], sha256="other")]):
                with self.assertRaises(ValueError):
                    bench.evaluate(rows, bad)

    def test_model_window_removes_same_pairs_from_every_arm(self):
        rows = list(bench.builds(("full", "memory"), 320, 0, "end"))
        lengths = {r["id"]: {"sha256":r["sha256"], "input_tokens":90 if r["id"] == "q01" else 80}
                   for r, _, _, _ in rows if r["arm"] == "full"}
        manifest = {"window_tokens":100, "output_reserve":20, "full_inputs":lengths}
        kept, stats = bench.fit_pairs(rows, manifest)
        self.assertEqual(stats["overflow"], ["q01"])
        self.assertEqual(len(kept), len(rows)-2)
        self.assertNotIn("q01", {r["id"] for r, _, _, _ in kept})


if __name__ == "__main__":
    unittest.main()
