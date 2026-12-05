"""Build, inspect and score paired notebook contexts locally with the Python standard library."""
import argparse
from collections import defaultdict
from dataclasses import asdict
import hashlib
import json
import math
from pathlib import Path
import random
from statistics import mean

from memory_rules import Note, RULES, context, extract, profile, tags, visible


ROOT = Path(__file__).resolve().parent
ARMS = ("full", "recent", "lexical", "tags", "memory")
SYSTEM = ("根据截至提问时可见的笔记选答案。本人、转存与助手是材料来源。本人表态按适用条件和原记录日期判断，"
          "具体条件优先。推断需至少两次独立同向的本人实际评价，同向占比至少四分之三。相同经历编号或无编号的完全相同材料只计一次。"
          "排除的主题不能支持对应偏好。材料不足选 ?。只返回 JSON 对象，choice 为选项字母或 ?，"
          "refs 为最少且足以支持结论的原文编号数组（如 r1@1），选 ? 时数组为空。")


def load(name):
    return json.loads((ROOT / (name + ".json")).read_text(encoding="utf-8"))


def packed(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"), sort_keys=True)


def digest(value):
    return hashlib.sha256(packed(value).encode()).hexdigest()


def add_noise(notes, count, position):
    if not count:
        return notes
    index = {"front": 0, "middle": len(notes)//2, "end": len(notes)}[position]
    session = notes[min(index, len(notes)-1)].session
    templates = ["图书馆复习区的台灯贴了编号{}，仅作清点。", "公交站的路线图有一张贴纸，物品编号{}。",
                 "会议纪要归档时贴的纸签编号为{}。", "晚餐配送的纸箱上印有流水号{}。",
                 "游泳馆入口柜子的挂牌编号为{}。", "展厅借来的白色花瓶登记号是{}。"]
    extra = [Note(f"n{i+1}", 1, session, -count+i, "转存", templates[i % len(templates)].format(i+1), "")
             for i in range(count)]
    return notes[:index] + extra + notes[index:]


def builds(arms, budget, noise, position, split="dev"):
    notebooks = load("notebooks")
    splits = load("splits")
    actors = [a for part in splits.values() for a in part]
    assert len(set(actors)) == len(actors) and set(actors) == set(notebooks)
    ids = set()
    for qid, actor, cutoff, question, choices in load("questions"):
        assert qid not in ids and 0 < cutoff <= len(notebooks[actor])
        assert len(set(choices)) == len(choices) == 2
        ids.add(qid)
        if split != "all" and actor not in splits[split]:
            continue
        notes = add_noise(visible(notebooks[actor], cutoff), noise, position)
        options = "\n".join(f"{c}. {v}" for c, v in zip("AB", choices))
        for arm in arms:
            content, refs = context(notes, question, arm, budget)
            prompt = f"笔记\n{content}\n\n问题\n{question}\n{options}\n?. 依据不足"
            messages = [{"role":"system", "content":SYSTEM}, {"role":"user", "content":prompt}]
            row = {"id":qid, "arm":arm, "messages":messages, "sha256":digest(messages)}
            yield row, actor, refs, len(content)


def evidence_score(cited, groups):
    if not groups:
        return int(not cited), int(not cited)
    best = max((len(cited & set(g)) / len(g) for g in groups))
    exact = any(cited == set(group) for group in groups)
    return best, int(exact)


def stage_report():
    fixture, books = load("stage_gold"), load("notebooks")
    report = {}
    for stage, cases in fixture.items():
        tp = fp = fn = 0
        missed = []
        for i, case in enumerate(cases, 1):
            if stage == "tags":
                body, labels = case
                for _, start, quote in labels:
                    assert body[start:start+len(quote)] == quote
                predicted = {(t.name, t.start, body[t.start:t.end]) for t in tags(body)}
            elif stage == "observations":
                role, body, labels = case
                assert all(spec[-1] in body for spec in labels)
                note = Note("source", 1, "2026-01-01", 1, role, body, "")
                predicted = {(e.key, e.scope, e.sign, e.kind, body[e.start:e.end]) for e in extract(note)}
            else:
                actor, cutoff, labels = case
                predicted = {(p.key, p.scope, p.status, p.sign) for p in profile(visible(books[actor], cutoff))}
            expected = set(map(tuple, labels))
            tp += len(predicted & expected)
            fp += len(predicted - expected)
            fn += len(expected - predicted)
            if predicted != expected:
                missed.append(i)
        report[stage] = {"cases":len(cases), "tp":tp, "fp":fp, "fn":fn, "f1":round(2*tp/(2*tp+fp+fn), 4),
                         "mismatch_rows":missed}
    return report


def diagnose(rows):
    gold = load("gold")
    buckets = defaultdict(list)
    full = {r["id"]: (refs, size) for r, _, refs, size in rows if r["arm"] == "full"}
    if set(gold) != {q[0] for q in load("questions")}:
        raise ValueError("Question/gold IDs do not match")
    for row, _, refs, size in rows:
        key = row["id"]
        _, answer, groups = gold[key]
        assert answer in {"A", "B", "?"} and bool(groups) == (answer != "?")
        assert all(group and len(group) == len(set(group)) and set(group) <= full[key][0] for group in groups)
        coverage = evidence_score(refs, groups)[0] if groups else None
        buckets[row["arm"]].append((key, size, coverage))
    result = {}
    for arm, items in buckets.items():
        recalls = [v for _, _, v in items if v is not None]
        result[arm] = {"questions":len(items), "answerable":len(recalls), "context_chars":sum(i[1] for i in items),
                       "evidence_complete":sum(v == 1 for v in recalls), "mean_evidence_recall":round(mean(recalls), 4),
                       "incomplete":[k for k, _, v in items if v is not None and v < 1]}
    return result


def quantile(values, fraction):
    values = sorted(values)
    return values[max(0, math.ceil(len(values)*fraction)-1)]


def paired_ci(pairs):
    """Paired question mean, percentile cluster bootstrap over notebooks."""
    clusters = list(pairs.values())
    rng = random.Random(20261205)
    draws = []
    for _ in range(2000):
        sample = rng.choices(clusters, k=len(clusters))
        draws.append(100 * mean(v for group in sample for v in group))
    delta = 100 * mean(v for group in clusters for v in group)
    return [round(v, 2) for v in (delta, quantile(draws, .025), quantile(draws, .975))]


def fit_pairs(rows, manifest):
    """Apply one tokenizer preflight to all arms before paired quality scoring."""
    window, reserve = manifest["window_tokens"], manifest["output_reserve"]
    if type(window) is not int or type(reserve) is not int or not 0 < reserve < window:
        raise ValueError("Invalid model window or output reserve")
    full = {r["id"]: r for r, _, _, _ in rows if r["arm"] == "full"}
    lengths = manifest["full_inputs"]
    if set(lengths) != set(full):
        raise ValueError("Preflight must cover every full input in the split")
    overflow = []
    for q, r in full.items():
        item = lengths[q]
        length = item["input_tokens"]
        if r["sha256"] != item["sha256"] or type(length) is not int or length < 0:
            raise ValueError(f"Preflight input mismatch for {q}")
        if length + reserve > window:
            overflow.append(q)
    kept = [row for row in rows if row[0]["id"] not in overflow]
    return kept, {"pairs": len(full), "fitting": len(full)-len(overflow), "overflow": overflow,
                  "overflow_rate": len(overflow)/len(full), "window_tokens":window, "output_reserve":reserve}


def evaluate(rows, predictions):
    gold = load("gold")
    expected = {(r["id"], r["arm"]) for r, _, _, _ in rows}
    records = {}
    for p in predictions:
        key = p["id"], p["arm"]
        if key in records:
            raise ValueError(f"Duplicate response {key}")
        records[key] = p
    if set(records) != expected:
        raise ValueError("Expected exactly one prediction per selected question and arm")
    scores = defaultdict(dict)
    groups = defaultdict(dict)
    for r, actor, shown, _ in rows:
        q, arm = r["id"], r["arm"]
        p = records[q, arm]
        if p["sha256"] != r["sha256"]:
            raise ValueError(f"Input mismatch for {q} {arm}")
        kind, choice, evidence = gold[q]
        outcome = p["choice"]
        if outcome not in {"A", "B", "?", "ERROR"}:
            raise ValueError(f"Unknown answer {outcome}")
        if not isinstance(p["refs"], list) or not all(isinstance(i, str) for i in p["refs"]):
            raise ValueError("Expected an array of source-version IDs")
        cited = set(p["refs"])
        correct = int(outcome == choice)
        exact = evidence_score(cited, evidence)[1] if cited <= shown else 0
        scores[arm][q] = {"correct":correct, "grounded":correct * exact,
                          "invalid_ref":int(not cited <= shown), "refusal":int(outcome == "?"),
                          "error":int(outcome == "ERROR")}
        groups[q] = actor, kind, choice
        for metric in ["input_tokens", "output_tokens", "latency_ms"]:
            v = p[metric]
            if isinstance(v, bool) or not isinstance(v, (int, float)) or not math.isfinite(v) or v < 0:
                raise ValueError(f"Invalid {metric} for {q}")
            if metric.endswith("_tokens") and not isinstance(v, int):
                raise ValueError(f"Expected integer {metric}")
            scores[arm][q][metric] = v
    result = {}
    for arm, items in scores.items():
        def values(metric):
            return [s[metric] for s in items.values()]
        def rate(metric, questions):
            return round(mean(items[q][metric] for q in questions), 4) if questions else None
        result[arm] = {m:rate(m, list(items)) for m in ["correct", "grounded", "error", "invalid_ref"]}
        for abstain, label in [(True, "unknown_refusal"), (False, "answerable_refusal")]:
            subset = [q for q in items if (groups[q][2] == "?") == abstain]
            result[arm][label] = rate("refusal", subset)
        result[arm]["by_task"] = {}
        for kind in sorted({g[1] for g in groups.values()}):
            subset = [q for q in items if groups[q][1] == kind]
            result[arm]["by_task"][kind] = {"n":len(subset), "accuracy":rate("correct", subset)}
        for m in ["input_tokens", "output_tokens"]:
            result[arm][m] = sum(values(m))
        result[arm]["latency_ms_p50_p95"] = [quantile(values("latency_ms"), f) for f in [.5, .95]]
        if arm == "full":
            continue
        for metric in ["correct", "grounded"]:
            pairs = defaultdict(list)
            for q, item in items.items():
                pairs[groups[q][0]].append(item[metric] - scores["full"][q][metric])
            result[arm][metric + "_delta_pp_ci95"] = paired_ci(pairs)
        full_tokens = sum(s["input_tokens"] for s in scores["full"].values())
        result[arm]["input_token_savings_pct"] = (round(100*(1-sum(values("input_tokens"))/full_tokens), 2)
                                                   if full_tokens else None)
        full_tail = quantile([s["latency_ms"] for s in scores["full"].values()], .95)
        result[arm]["p95_latency_delta_ms"] = quantile(values("latency_ms"), .95) - full_tail
        result[arm]["accuracy_regressions"] = [q for q in items if items[q]["correct"] < scores["full"][q]["correct"]]
        result[arm]["accuracy_gains"] = [q for q in items if items[q]["correct"] > scores["full"][q]["correct"]]
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["inspect", "trace", "prepare", "score"])
    parser.add_argument("--question", help="trace the visible sources, tags and profile for one question")
    parser.add_argument("--budget", type=int, default=320, help="compact history capacity in Unicode code points")
    parser.add_argument("--noise", type=int, default=0)
    parser.add_argument("--split", choices=["dev", "challenge", "all"], default="dev")
    parser.add_argument("--position", choices=["front", "middle", "end"], default="middle")
    parser.add_argument("--arms", choices=ARMS, nargs="+", default=ARMS)
    parser.add_argument("--output", type=Path, help="write UTF-8 prompt JSONL or report JSON")
    parser.add_argument("--predictions", type=Path, help="read externally collected JSONL")
    parser.add_argument("--fit-manifest", type=Path, help="score only full inputs fitting the measured model window")
    args = parser.parse_args()
    if args.budget < 1 or args.noise < 0 or len(set(args.arms)) != len(args.arms):
        parser.error("Set a positive budget, nonnegative noise count and unique arms")
    if args.command in {"inspect", "score"} and "full" not in args.arms:
        parser.error("Include the full arm as the paired baseline")
    if args.fit_manifest and args.command != "score":
        parser.error("--fit-manifest applies to score")
    rows = list(builds(args.arms, args.budget, args.noise, args.position, args.split))
    if args.command == "prepare":
        output = "\n".join(packed(row) for row, _, _, _ in rows)
    elif args.command == "trace":
        question = next((q for q in load("questions") if q[0] == args.question), None)
        if not question or not any(r["id"] == args.question for r, _, _, _ in rows):
            parser.error("trace needs a --question ID from the selected split")
        _, actor, cutoff, _, _ = question
        notes = add_noise(visible(load("notebooks")[actor], cutoff), args.noise, args.position)
        details = {}
        for n in notes:
            labels = [dict(asdict(t), quote=n.text[t.start:t.end]) for t in tags(n.text, n.reviews)]
            spans = [dict(asdict(e), quote=n.text[e.start:e.end]) for e in extract(n)]
            details[n.ref] = {"text":n.text, "role":n.role, "tags":labels, "observations":spans}
        output = json.dumps({"version":RULES["version"], "sources":details, "profile":[asdict(p) for p in profile(notes)],
                             "inputs":[r for r, _, _, _ in rows if r["id"] == args.question]}, ensure_ascii=False, indent=2)
    else:
        if args.command == "inspect":
            report = diagnose(rows)
            if args.split in {"dev", "all"}:
                report["dev_stage_metrics"] = stage_report()
        else:
            if not args.predictions:
                parser.error("score requires --predictions")
            preflight = None
            if args.fit_manifest:
                manifest = json.loads(args.fit_manifest.read_text(encoding="utf-8-sig"))
                rows, preflight = fit_pairs(rows, manifest)
            responses = [json.loads(s) for s in args.predictions.read_text(encoding="utf-8-sig").splitlines() if s.strip()]
            report = evaluate(rows, responses)
            if preflight is not None:
                report["window_preflight"] = preflight
        files = ("rules.json", "notebooks.json", "questions.json", "gold.json", "splits.json", "stage_gold.json",
                 "memory_rules.py", "bench.py")
        # Hash text with normalized newlines so Windows and Linux reproduce the manifest.
        hashes = {f: hashlib.sha256((ROOT / f).read_text(encoding="utf-8").encode()).hexdigest() for f in files}
        output = json.dumps({"rules":RULES["version"], "command":args.command, "files_sha256":hashes,
                             "budget":args.budget, "noise":args.noise,
                             "position":args.position, "split":args.split, "results":report}, ensure_ascii=False, indent=2)
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(output + "\n", encoding="utf-8")
    else:
        print(output)


if __name__ == "__main__":
    main()
