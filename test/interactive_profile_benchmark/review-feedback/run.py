"""Prepare paired production payloads; run only the four frozen readers for this experiment."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import importlib.util
import os
from pathlib import Path
import random
import shutil
import subprocess

HERE = Path(__file__).resolve().parent
PARENT = HERE.parent
spec = importlib.util.spec_from_file_location("interactive_readers", PARENT / "run.py")
readers = importlib.util.module_from_spec(spec)
spec.loader.exec_module(readers)
read, dump, digest, jar = readers.read, readers.dump, readers.digest, readers.jar
ROOT = readers.ROOT
WORK = ROOT / ".build" / "review-feedback"
RESULTS = HERE / "results"
readers.RESULTS = RESULTS
readers.SEED = 67029


def runtime():
    return [WORK / "app", WORK / "driver", jar("org.json", "json", "20180813"),
            jar("org.jetbrains.kotlin", "kotlin-stdlib", "2.0.21"),
            jar("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.8.1")]


def classpath(paths):
    return os.pathsep.join(map(str, paths))


def build(snapshot):
    if (RESULTS / "manifest.json").exists():
        raise ValueError("This run already has a frozen application binary")
    if not (WORK / "app").exists():
        shutil.copytree(snapshot, WORK / "app")
    compiler = [jar("org.jetbrains.kotlin", name, version) for name, version in [
        ("kotlin-compiler-embeddable", "2.0.21"), ("kotlin-stdlib", "2.0.21"),
        ("kotlin-script-runtime", "2.0.21"), ("kotlin-reflect", "1.6.10"), ("kotlin-daemon-embeddable", "2.0.21")]]
    compiler += [jar("org.jetbrains.intellij.deps", "trove4j", "1.0.20200330"),
                 jar("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.6.4"),
                 jar("org.jetbrains", "annotations", "23.0.0")]
    subprocess.run([readers.java(), "-cp", classpath(compiler), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                    "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-Xfriend-paths=" + str(WORK / "app"),
                    "-classpath", classpath([p for p in runtime() if p != WORK / "driver"]),
                    "-d", str(WORK / "driver"), str(ROOT / "utils/Hex.kt"), str(HERE / "FeedbackFixture.kt")], check=True)


def freeze():
    if (RESULTS / "manifest.json").exists():
        raise ValueError("Inputs are frozen; keep the original manifest")
    cfg = read(HERE / "protocol.json")
    assert cfg["model"] == readers.MODEL
    persons = {p["id"]: p for p in read(PARENT / "people.json")}
    originals = PARENT / "results"
    packets = read(originals / "inputs-1.json")
    inputs = []
    provenance = []
    for c in cfg["cases"]:
        previous = next(r for r in packets if r["arm"] == cfg["first_arm"] and r["person"] == c["person"])
        archive = originals / "answers" / (previous["blind_id"] + ".json")
        ans = read(archive)
        assert ans["request_sha256"] == previous["request_sha256"] == digest(previous["messages"])
        person = persons[c["person"]]
        inputs.append(dict(c, model=cfg["model"], writer_note=person["turns"][0], writer_raw=ans["raw"], notes=person["notes"]))
        provenance.append({"person": c["person"], "raw_file": archive.relative_to(PARENT).as_posix(),
                           "answer_sha256": digest(archive.read_bytes()), "request_sha256": ans["request_sha256"]})
    dump(WORK / "cases.json", inputs)
    subprocess.run([readers.java(), "-Dfile.encoding=UTF-8", "-cp", classpath(runtime()),
                    "com.pebblepile.android.benchmark.FeedbackFixture", str(WORK / "cases.json"), str(WORK / "packets.json")], check=True)
    rows = read(WORK / "packets.json")
    assert len(rows) == 4
    for r in rows:
        r["blind_id"] = readers.opaque(r)
        r["request_sha256"] = digest(r["messages"])
        assert r["version"] == "interactive-profile-2"
    from json import loads
    for person in persons:
        pair = [r for r in rows if r["person"] == person]
        if not pair:
            continue
        assert sorted(r["arm"] for r in pair) == sorted(cfg["conditions"])
        a, b = pair
        assert a["messages"][0] == b["messages"][0]
        mats = [loads(r["messages"][1]["content"]) for r in pair]
        for data in mats:
            assert len(data["history"]) == len(persons[person]["notes"]) + 1
        for data in mats:
            data.pop("profile")
        assert mats[0] == mats[1], "Unexpected context change outside the profile field"
    random.Random(67029).shuffle(rows)
    dump(RESULTS / "packets.json", rows)
    files = [HERE / name for name in ("protocol.json", "FeedbackFixture.kt", "run.py", "README.md")]
    files += [PARENT / "run.py", PARENT / "people.json", ROOT / "utils/Hex.kt", RESULTS / "packets.json"]
    dump(RESULTS / "manifest.json", {"model": readers.MODEL, "effort":"low", "seed":67029, "first_writers":provenance,
         "files_sha256": {p.relative_to(ROOT).as_posix(): digest(p.read_bytes()) for p in files},
         "app_classes_sha256": digest([[p.relative_to(WORK / "app").as_posix(), digest(p.read_bytes())]
                                        for p in sorted((WORK / "app").rglob("*.class"))])})


def answer():
    rows = read(RESULTS / "packets.json")
    manifest = read(RESULTS / "manifest.json")
    for relative, expected in manifest["files_sha256"].items():
        assert digest((ROOT / relative).read_bytes()) == expected
    with ThreadPoolExecutor(max_workers=2) as pool:
        list(pool.map(readers.call_reader, rows))
    from json import loads
    blind = []
    for row in rows:
        ans = read(RESULTS / "answers" / (row["blind_id"] + ".json"))
        assert ans["request_sha256"] == row["request_sha256"]
        raw = ans["raw"].strip()
        if raw.startswith("```json") and raw.endswith("```"):
            raw = raw[7:-3].strip()
        reply = loads(raw)["reply"]
        question = loads(row["messages"][1]["content"])["note"]
        blind.append({"id":row["blind_id"], "task":question, "reply":reply})
    random.Random(51247).shuffle(blind)
    dump(WORK / "blind.json", blind)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("action", choices=["build", "freeze", "answer"])
    ap.add_argument("--snapshot", type=Path)
    args = ap.parse_args()
    if args.action == "build":
        if not args.snapshot:
            ap.error("--snapshot must point to production classes/debug")
        build(args.snapshot)
    elif args.action == "freeze":
        freeze()
    else:
        answer()
