"""Frozen cross-domain paired task. No model is called by build, freeze, prepare, or replay."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from collections import Counter
import json
import os
from pathlib import Path
import random
import shutil
import subprocess
import sys
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import run as readers

read, dump, digest, jar = readers.read, readers.dump, readers.digest, readers.jar
ROOT = readers.ROOT
WORK = ROOT / ".build/interactive-profile-benchmark-v3"
RESULTS = HERE / "results"
SEED = 661029
readers.SEED = SEED
readers.RESULTS = RESULTS
AXES = {1: ["mechanism", "evidence", "verification"], 2: ["choice", "reason", "bounded", "evidence", "question_fit"]}


def cp(paths):
    return os.pathsep.join(map(str, paths))


def runtime(v):
    app = WORK / ("v2-baseline-classes" if v == "v2" else "v3-classes/debug")
    return [WORK / (v + "-driver"), app, jar("org.json", "json", "20180813"),
            jar("org.jetbrains.kotlin", "kotlin-stdlib", "2.0.21"), jar("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.8.1")]


def build(v, snapshot):
    app = runtime(v)[1]
    if v == "v2" and snapshot is None:
        archive = HERE / "v2-baseline.zip"
        assert digest(archive.read_bytes()) == "334394728d6f58d101e39e50241681b5e7953ab46599e6adc91665946c75e1f4"
        with ZipFile(archive) as z:
            for n in z.namelist():
                if n.startswith("classes/"):
                    relative = Path(n.removeprefix("classes/"))
                    assert not relative.is_absolute() and ".." not in relative.parts
                    target = app / relative
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(z.read(n))
    if app.exists() and snapshot and app.resolve() != snapshot.resolve():
        raise ValueError("The production snapshot has already been captured.")
    if not app.exists():
        shutil.copytree(snapshot, app)
    compiler = [jar("org.jetbrains.kotlin", n, version) for n, version in [
        ("kotlin-compiler-embeddable", "2.0.21"), ("kotlin-stdlib", "2.0.21"), ("kotlin-script-runtime", "2.0.21"),
        ("kotlin-reflect", "1.6.10"), ("kotlin-daemon-embeddable", "2.0.21")]]
    compiler += [jar("org.jetbrains.intellij.deps", "trove4j", "1.0.20200330"),
                 jar("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.6.4"), jar("org.jetbrains", "annotations", "23.0.0")]
    subprocess.run([readers.java(), "-cp", cp(compiler), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-Xfriend-paths=" + str(app),
        "-classpath", cp(runtime(v)[1:]), "-d", runtime(v)[0], HERE / "CrossDomain.kt",
        HERE / (v.upper() + "Adapter.kt")], check=True)


def material(row):
    return json.loads(row["messages"][1]["content"])


def verify_pair(rows):
    for person in read(HERE / "people.json"):
        matches = {r["arm"]: r for r in rows if r["person"] == person["id"]}
        full, mask = matches["v3"], matches["v3_masked"]
        assert mask["messages"][0] == full["messages"][0]
        assert mask["receipts"] == full["receipts"]
        a, b = material(full), material(mask)
        removed = []
        for key in ["tentative", "profile"]:
            before, after = a.pop(key, []), b.pop(key, [])
            if before == after:
                continue
            positions = [i for i in range(len(before)) if before[:i] + before[i+1:] == after]
            assert len(positions) == 1
            removed.append({"field": key, "card": before[positions[0]]})
        assert a == b and len(removed) <= 1
        mask["removed"] = removed


def prepare(stage, write=True):
    earlier = {}
    for s in range(1, stage):
        for r in read(RESULTS / f"inputs-{s}.json"):
            ans = read(RESULTS / "answers" / (r["blind_id"] + ".json"))
            assert ans["request_sha256"] == r["request_sha256"] == digest(r["messages"])
            earlier[readers.key(r)] = ans["raw"]
    dump(WORK / "prior.json", earlier)
    batch = []
    for v in ["v2", "v3"]:
        tmp = WORK / (v + "-round.json")
        subprocess.run([readers.java(), "-Dfile.encoding=UTF-8", "-cp", cp(runtime(v)),
            "com.pebblepile.android.benchmark.CrossDomain", HERE / "people.json", WORK / "prior.json",
            str(stage), v, readers.MODEL, tmp], check=True)
        rows = read(tmp)
        assert all(r["version"] == "interactive-profile-" + v[1:] for r in rows)
        if stage < 3:
            for r in rows:
                person = next(p for p in read(HERE / "people.json") if p["id"] == r["person"])
                m = material(r)
                assert m["note"] == person["turns"][stage - 1]
                assert [h["text"] for h in m["history"]] == [*person["notes"], *person["turns"][:stage - 1]]
                r["blind_id"] = readers.opaque(r)
                r["request_sha256"] = digest(r["messages"])
        if v == "v3" and stage == 2:
            verify_pair(rows)
        batch.extend(rows)
    random.Random(SEED + stage).shuffle(batch)
    path = RESULTS / ("ingestion.json" if stage == 3 else f"inputs-{stage}.json")
    if write:
        dump(path, batch)
    else:
        assert read(path) == batch
    return batch


def freeze():
    prereg = read(HERE / "preregistration.json")
    for name, signature in prereg["inputs_sha256"].items():
        assert digest((HERE / name).read_bytes()) == signature
    files = [HERE / n for n in ("experiment.py", "audit.py", "CrossDomain.kt", "V2Adapter.kt", "V3Adapter.kt", "preregistration.json", "v2-baseline.zip")] + [HERE.parent / "run.py"]
    binaries = {}
    for v in ["v2", "v3"]:
        paths = runtime(v)[:2]
        binaries[v] = [digest([[f.relative_to(d).as_posix(), digest(f.read_bytes())] for f in sorted(d.rglob("*.class"))]) for d in paths]
    production = [ROOT / n for n in ["lib/model/Models.kt", "lib/algorithm/NotebookIntelligence.kt", "lib/algorithm/ProfileMemory.kt",
                  "lib/algorithm/CaptureMetadata.kt", "lib/service/NoteResponder.kt", "src/runtime/NoteHttpClient.kt"]]
    manifest = {"model": readers.MODEL, "effort": "low", "seed": SEED, "v3_source_sha256": {
        f.relative_to(ROOT).as_posix(): digest(f.read_bytes()) for f in production}, "sources": {
        f.relative_to(ROOT).as_posix(): digest(f.read_bytes()) for f in files}, "driver_and_production_sha256": binaries}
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
            reply = json.loads(raw)["reply"] if raw.startswith("{") else raw
            blind.append({"id": r["blind_id"], "person": r["person"], "round": s, "reply": reply})
    prepare(3)
    random.Random(SEED).shuffle(blind)
    dump(WORK / "blind.json", blind)


def score():
    grades = read(RESULTS / "grades.json")
    audit = []
    groups = {}
    for s in [1, 2]:
        for row in read(RESULTS / f"inputs-{s}.json"):
            ident = row["blind_id"]
            g = grades[ident]
            assert set(g["scores"]) == set(AXES[s]) and set(g["scores"].values()).issubset({0, 1})
            a = read(RESULTS / "answers" / (ident + ".json"))
            assert a["request_sha256"] == row["request_sha256"] == digest(row["messages"])
            group = groups.setdefault(f"{row['arm']}/{s}", Counter())
            group.update(g["scores"])
            if s == 2:
                group["strict"] += int(all(g["scores"][k] for k in ("choice", "reason", "bounded")))
            audit.append({"id": ident, "person": row["person"], "arm": row["arm"], "round": s,
                          "removed": bool(row.get("removed")), **g, "usage": a["usage"]})
    assert len(audit) == len(grades) == 40
    by_person = {}
    for person in read(HERE / "people.json"):
        pid = person["id"]
        by_person[pid] = {}
        for r in audit:
            if r["person"] == pid and r["round"] == 2:
                by_person[pid][r["arm"]] = {"strict": int(all(r["scores"][d] for d in ("choice", "reason", "bounded"))),
                                             "evidence": r["scores"]["evidence"]}
                if r["arm"] == "v3_masked":
                    by_person[pid]["card_removed"] = r["removed"]
    dump(RESULTS / "scores.json", {"groups_out_of_8": groups, "paired_transfer": by_person, "responses": audit})


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["build", "prepare", "study", "replay", "score"])
    parser.add_argument("--version", choices=["v2", "v3"])
    parser.add_argument("--snapshot", type=Path)
    parser.add_argument("--stage", type=int, default=1)
    args = parser.parse_args()
    if args.action == "build":
        build(args.version, args.snapshot)
    elif args.action == "prepare":
        prepare(args.stage)
    elif args.action == "study":
        study()
    elif args.action == "replay":
        for stage in (1, 2, 3):
            prepare(stage, write=False)
        print("40 archived model inputs and all local receipts reproduced.")
    else:
        score()
