"""Rerun v2 on the three original people or two sealed holdouts, with a fifth product-default arm."""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import random
from statistics import median
import subprocess
import sys

BASE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(BASE))
import run as protocol

V2 = BASE / "v2"
ARMS = [*protocol.ARMS, "default_profile"]


def configure(variant):
    protocol.HERE = BASE if variant == "original" else BASE / "holdout"
    protocol.RESULTS = V2 / variant
    protocol.WORK = protocol.ROOT / ".build" / "interactive-profile-benchmark-v2" / variant
    protocol.WORK.mkdir(parents=True, exist_ok=True)
    protocol.SEED = {"original": 93201, "holdout": 93202}[variant]


def freeze():
    files = [BASE / "run.py", BASE / "rubric.json", protocol.HERE / "people.json", protocol.HERE / "rubric.json",
             V2 / "jvm/ProfileFixture.kt", V2 / "fixture.init.gradle", Path(__file__)] + [
        protocol.ROOT / path for path in ["lib/algorithm/ProfileMemory.kt", "lib/algorithm/NotebookIntelligence.kt",
        "lib/algorithm/CaptureMetadata.kt", "lib/model/Models.kt", "lib/service/NoteResponder.kt", "src/runtime/NoteHttpClient.kt"]]
    frozen = {"model_requested": protocol.MODEL, "reasoning": "low", "seed": protocol.SEED, "compact_budget": 275,
              "full_and_default_budget": 12000, "arms": ARMS, "source_sha256": {
        p.relative_to(protocol.ROOT).as_posix(): protocol.digest(p.read_bytes()) for p in files}}
    path = protocol.RESULTS / "manifest.json"
    if path.exists() and protocol.read(path) != frozen:
        raise ValueError("冻结指纹发生变化。请用新的结果目录记录下一次实验。")
    protocol.dump(path, frozen)


def prepare(round_no):
    earlier = {}
    for r in range(1, round_no):
        for item in protocol.read(protocol.RESULTS / f"inputs-{r}.json"):
            ans = protocol.read(protocol.RESULTS / "answers" / f"{protocol.opaque(item)}.json")
            assert ans["request_sha256"] == protocol.digest(item["messages"])
            earlier[protocol.key(item)] = ans["raw"]
    protocol.dump(protocol.WORK / "completed.json", earlier)
    classes = protocol.WORK.parent / "classes"
    cp = [classes / "debugUnitTest", classes / "debug", protocol.jar("org.json", "json", "20180813"),
          protocol.jar("org.jetbrains.kotlin", "kotlin-stdlib", "2.0.21")]
    subprocess.run([protocol.java(), "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join(map(str, cp)),
                    "com.pebblepile.android.benchmark.ProfileFixture", protocol.HERE / "people.json",
                    protocol.WORK / "completed.json", str(round_no), str(protocol.BUDGET), protocol.MODEL,
                    protocol.WORK / "next.json"], check=True)
    rows = protocol.read(protocol.WORK / "next.json")
    if round_no == 5:
        protocol.dump(protocol.RESULTS / "ingestion.json", rows)
        return
    for item in rows:
        item["blind_id"] = protocol.opaque(item)
        item["request_sha256"] = protocol.digest(item["messages"])
        item["input_codepoints"] = sum(len(m["content"]) for m in item["messages"])
        assert item["version"] == "interactive-profile-2"
    for person in protocol.read(protocol.HERE / "people.json"):
        exact = {p["arm"]: p["messages"][1]["content"] for p in rows if p["person"] == person["id"]}
        assert exact["compact_general"] == exact["compact_profile"]
        assert exact["raw_general"] == exact["raw_profile"]
        full = len(person["notes"]) + round_no - 1
        parsed = {k: json.loads(v) for k, v in exact.items()}
        assert all(p["note"] == person["turns"][round_no - 1] for p in parsed.values())
        assert len(parsed["raw_general"]["history"]) == len(parsed["default_profile"]["history"]) == full
        assert len(parsed["compact_general"]["history"]) < full
    random.Random(protocol.SEED + round_no).shuffle(rows)
    protocol.dump(protocol.RESULTS / f"inputs-{round_no}.json", rows)


def score():
    from score import AXES
    totals = {}
    details = []
    scores = protocol.read(protocol.RESULTS / "blind-scores.json")
    for r, axes in AXES.items():
        for p in protocol.read(protocol.RESULTS / f"inputs-{r}.json"):
            ident = protocol.opaque(p)
            g = scores[ident]
            a = protocol.read(protocol.RESULTS / "answers" / f"{ident}.json")
            assert a["request_sha256"] == p["request_sha256"] == protocol.digest(p["messages"])
            assert set(g["scores"]) == set(axes) and set(g["scores"].values()) <= {0, 1}
            m = json.loads(p["messages"][1]["content"])
            details.append(dict(id=ident, person=p["person"], arm=p["arm"], round=r, **g, usage=a["usage"],
                                material_characters=len(p["messages"][1]["content"]), elapsed_seconds=a["elapsed_seconds"],
                                selected_sources=[h["record"] for h in m["history"]], profile=m.get("profile", [])))
    assert len(details) == len(scores) == len(ARMS) * 4 * len(protocol.read(protocol.HERE / "people.json"))
    for arm in ARMS:
        rows = [r for r in details if r["arm"] == arm]
        dimensions, tokens, errors = Counter(), Counter(), Counter()
        for r in rows:
            dimensions.update(r["scores"])
            errors.update(r["flags"])
            tokens.update({k: v for k, v in (r["usage"] or {}).items() if isinstance(v, int)})
        totals[arm] = {"dimensions": dimensions,
                       "profile": sum(v for k, v in dimensions.items() if not k.startswith("fact")),
                       "facts": dimensions["fact1"] + dimensions["fact2"],
                       "flags": errors, "reported_tokens": tokens, "material_characters": sum(r["material_characters"] for r in rows),
                       "median_seconds": median(r["elapsed_seconds"] for r in rows)}
    writers = {}
    for arm in [a for a in ARMS if a.endswith("_profile")]:
        receipts = [t for s in protocol.read(protocol.RESULTS / "ingestion.json") if s["arm"] == arm for t in s["receipts"]]
        kept = [t for r in receipts for t in r["validated"] if t["stored"]]
        writers[arm] = {"proposed": sum(r["proposed_count"] for r in receipts), "stored": len(kept),
                        "stored_profile_basis": Counter(t["basis"] for t in kept if t["dimension"])}
    protocol.dump(protocol.RESULTS / "scores.json", {"groups": totals, "writer_receipts": writers, "per_response": details})


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--variant", required=True, choices=["original", "holdout"])
    parser.add_argument("action", choices=["freeze", "prepare", "study", "blind", "score"])
    parser.add_argument("--round", type=int, default=1)
    opts = parser.parse_args()
    configure(opts.variant)
    if opts.action == "study":
        freeze()
        for step in range(1, 5):
            prepare(step)
            protocol.answer(step, 4, None)
            print(f"{opts.variant} round {step} complete", flush=True)
        prepare(5)
        protocol.blind()
    elif opts.action == "prepare":
        prepare(opts.round)
    elif opts.action == "freeze":
        freeze()
    elif opts.action == "blind":
        protocol.blind()
    else:
        score()
