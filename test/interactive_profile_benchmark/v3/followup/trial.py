"""Fresh v4 transfer trial using the v3 readers and original v2 binary baseline."""
import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import random
import shutil
import subprocess
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import experiment as first

read, dump, digest, readers = first.read, first.dump, first.digest, first.readers
WORK = first.WORK / "followup"
RESULTS = HERE / "results"
SEED = 741905
readers.RESULTS, readers.SEED = RESULTS, SEED


def runtime(version):
    if version == "v2":
        # The original driver handles the v2 arm identically and is separately reproducible.
        return first.runtime("v2")
    return [WORK / "v4-driver", WORK / "v4-classes", *first.runtime("v3")[2:]]


def build(snapshot):
    paths = runtime("v4")
    if not paths[1].exists():
        shutil.copytree(snapshot, paths[1])
    compiler = [first.jar("org.jetbrains.kotlin", n, v) for n, v in [
        ("kotlin-compiler-embeddable", "2.0.21"), ("kotlin-stdlib", "2.0.21"), ("kotlin-script-runtime", "2.0.21"),
        ("kotlin-reflect", "1.6.10"), ("kotlin-daemon-embeddable", "2.0.21")]]
    compiler += [first.jar("org.jetbrains.intellij.deps", "trove4j", "1.0.20200330"),
        first.jar("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.6.4"), first.jar("org.jetbrains", "annotations", "23.0.0")]
    subprocess.run([readers.java(), "-cp", first.cp(compiler), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-Xfriend-paths=" + str(paths[1]),
        "-classpath", first.cp(paths[1:]), "-d", paths[0], HERE / "CrossDomain.kt", HERE / "V4Adapter.kt"], check=True)


def exec_driver(version, stage, people, earlier, out):
    subprocess.run([readers.java(), "-Dfile.encoding=UTF-8", "-cp", first.cp(runtime(version)),
        "com.pebblepile.android.benchmark.CrossDomain", people, earlier, str(stage), version, readers.MODEL, out], check=True)
    rows = read(out)
    assert all(r["version"] == "interactive-profile-" + version[1:] for r in rows)
    return rows


def prepare(stage, write=True):
    earlier = {}
    for s in range(1, stage):
        for r in read(RESULTS / f"inputs-{s}.json"):
            a = read(RESULTS / "answers" / (r["blind_id"] + ".json"))
            assert a["request_sha256"] == r["request_sha256"] == digest(r["messages"])
            earlier[readers.key(r)] = a["raw"]
    dump(WORK / "prior.json", earlier)
    rows = []
    people = {p["id"]: p for p in read(HERE / "people.json")}
    for v in ("v2", "v4"):
        data = exec_driver(v, stage, HERE / "people.json", WORK / "prior.json", WORK / (v + ".json"))
        if stage < 3:
            for r in data:
                m, p = first.material(r), people[r["person"]]
                assert m["note"] == p["turns"][stage - 1]
                assert [h["text"] for h in m["history"]] == [*p["notes"], *p["turns"][:stage - 1]]
                r["blind_id"], r["request_sha256"] = readers.opaque(r), digest(r["messages"])
        if v == "v4" and stage == 2:
            for pid in people:
                by_arm = {r["arm"]: r for r in data if r["person"] == pid}
                a, b = by_arm["v4"], by_arm["v4_masked"]
                assert a["messages"][0] == b["messages"][0] and a["receipts"] == b["receipts"]
                full, masked = first.material(a), first.material(b)
                removed = []
                for field in ("tentative", "profile"):
                    before, after = full.pop(field, []), masked.pop(field, [])
                    if before != after:
                        indices = [i for i in range(len(before)) if before[:i] + before[i+1:] == after]
                        assert len(indices) == 1
                        removed.append({"field": field, "card": before[indices[0]]})
                assert full == masked and len(removed) <= 1
                b["removed"] = removed
        rows.extend(data)
    random.Random(SEED + stage).shuffle(rows)
    path = RESULTS / ("ingestion.json" if stage == 3 else f"inputs-{stage}.json")
    if write:
        dump(path, rows)
    else:
        assert read(path) == rows
    return rows


def old_replay():
    """Apply v4 ingestion to frozen v3 writers' exact old responses; no new model call or answer evaluation."""
    previous = HERE.parent / "results"
    earlier = {}
    for r in read(previous / "inputs-1.json"):
        if r["arm"] == "v3":
            earlier[f"{r['person']}/v4/1"] = read(previous / "answers" / (r["blind_id"] + ".json"))["raw"]
    drop = WORK / "old-inputs.json"
    dump(drop, earlier)
    data = exec_driver("v4", 2, HERE.parent / "people.json", drop, WORK / "old-replay.json")
    receipt = []
    for r in data:
        if r["arm"] == "v4":
            m = first.material(r)
            receipt.append({"person": r["person"], "receipts": r["receipts"], "tentative": m.get("tentative", []), "profile": m.get("profile", [])})
    dump(RESULTS / "old-outputs-reingested.json", receipt)


def freeze():
    prereg = read(HERE / "preregistration.json")
    assert prereg["seed"] == SEED
    for name, signature in prereg["inputs_sha256"].items():
        assert digest((HERE / name).read_bytes()) == signature
    people = {p["id"]: p for p in read(HERE / "people.json")}
    for left, right in prereg["matched_pairs"]:
        assert people[left]["turns"] == people[right]["turns"]
    files = [HERE / x for x in ("people.json", "rubric.json", "preregistration.json", "trial.py", "audit.py", "V4Adapter.kt", "CrossDomain.kt")]
    files += [HERE.parent / "experiment.py", HERE.parent.parent / "run.py", HERE.parent / "v2-baseline.zip"]
    production = [first.ROOT / n for n in ("lib/model/Models.kt", "lib/algorithm/NotebookIntelligence.kt", "lib/algorithm/ProfileMemory.kt",
        "lib/algorithm/CaptureMetadata.kt", "lib/service/NoteResponder.kt", "src/runtime/NoteHttpClient.kt")]
    manifest = {"model": readers.MODEL, "effort": "low", "seed": SEED, "file_sha256": {
        f.relative_to(first.ROOT).as_posix(): digest(f.read_bytes()) for f in [*files, *production]},
        "class_set_sha256": {v: [digest([[f.relative_to(d).as_posix(), digest(f.read_bytes())] for f in sorted(d.rglob("*.class"))])
                                 for d in runtime(v)[:2]] for v in ("v2", "v4")}}
    path = RESULTS / "manifest.json"
    if path.exists():
        assert read(path) == manifest
    else:
        dump(path, manifest)


def study():
    freeze()
    blind = []
    for s in (1, 2):
        rows = prepare(s)
        with ThreadPoolExecutor(max_workers=4) as pool:
            list(pool.map(readers.call_reader, rows))
        for r in rows:
            a = read(RESULTS / "answers" / (r["blind_id"] + ".json"))
            raw = a["raw"].strip().removeprefix("```json").removesuffix("```").strip()
            blind.append({"id": r["blind_id"], "round": s, "person": r["person"],
                         "reply": json.loads(raw)["reply"] if raw.startswith("{") else raw})
    prepare(3)
    random.Random(SEED).shuffle(blind)
    dump(WORK / "blind.json", blind)


def score():
    grades, rows, groups = read(RESULTS / "grades.json"), [], {}
    for s in first.AXES:
        for p in read(RESULTS / f"inputs-{s}.json"):
            ident = p["blind_id"]
            g = grades[ident]
            assert set(g["scores"]) == set(first.AXES[s]) and set(g["scores"].values()).issubset({0, 1})
            a = read(RESULTS / "answers" / (ident + ".json"))
            assert a["request_sha256"] == p["request_sha256"] == digest(p["messages"])
            group = groups.setdefault(f"{p['arm']}/{s}", Counter())
            group.update(g["scores"])
            if s == 2:
                group["strict"] += int(all(g["scores"][k] for k in ("choice", "reason", "bounded")))
            rows.append({"id": ident, "person": p["person"], "arm": p["arm"], "round": s, "removed": bool(p.get("removed")),
                         **g, "usage": a["usage"]})
    assert len(rows) == len(grades) == len(read(HERE / "people.json")) * 5
    prereg = read(HERE / "preregistration.json")
    checks = {}
    for arm in ["v2", "v4", "v4_masked"]:
        matched = {r["person"]: r["scores"] for r in rows if r["arm"] == arm and r["round"] == 2}
        strict = {p: all(g[k] for k in ("choice", "reason", "bounded")) for p, g in matched.items()}
        checks[arm] = {"matched_pair_choice": [bool(matched[a]["choice"] and matched[b]["choice"]) for a, b in prereg["matched_pairs"]],
                       "matched_pair_strict": [strict[a] and strict[b] for a, b in prereg["matched_pairs"]],
                       "strict_by_cohort": {lane: sum(strict[p] for p in ids) for lane, ids in prereg["cohorts"].items()}}
    dump(RESULTS / "scores.json", {"groups": groups, "cohorts_and_matched_pairs": checks, "responses": rows})


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["build", "prepare", "study", "score", "replay", "old-replay"])
    parser.add_argument("--snapshot", type=Path)
    parser.add_argument("--stage", type=int, default=1)
    args = parser.parse_args()
    if args.action == "build":
        build(args.snapshot)
    elif args.action == "old-replay":
        old_replay()
    elif args.action == "prepare":
        prepare(args.stage)
    elif args.action == "study":
        study()
    elif args.action == "score":
        score()
    else:
        for s in (1, 2, 3):
            prepare(s, False)
        print("All v4 paired requests and ingestion receipts reproduce.")
