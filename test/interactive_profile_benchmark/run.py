"""Produce Android request envelopes, run isolated Codex readers, and verify paired data."""
import argparse
import concurrent.futures
import hashlib
import json
import os
from pathlib import Path
import random
import shutil
import subprocess
import sys
import tempfile
import time


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
RESULTS = HERE / "results"
WORK = ROOT / ".build" / "interactive-profile-benchmark"
MODEL = "gpt-6.2-sol"
BUDGET = 275
SEED = 40569
ARMS = ["raw_general", "raw_profile", "compact_general", "compact_profile"]
GUARD = "仅根据本条消息回答。不要调用工具、读取文件或向外部查询。"


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def dump(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    scratch = path.with_suffix(".tmp")
    scratch.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    scratch.replace(path)


def digest(data):
    if not isinstance(data, bytes):
        data = json.dumps(data, ensure_ascii=False, separators=(",", ":"), sort_keys=True).encode()
    return hashlib.sha256(data).hexdigest()


def key(p):
    return f"{p['person']}/{p['arm']}/{p['round']}"


def opaque(p):
    return digest([SEED, key(p)])[:12]


def sources():
    return [HERE / name for name in ["people.json", "rubric.json", "jvm/ProfileFixture.kt", "fixture.init.gradle", "run.py"]] + [
        ROOT / path for path in ["lib/algorithm/ProfileMemory.kt", "lib/algorithm/NotebookIntelligence.kt",
        "lib/algorithm/CaptureMetadata.kt", "lib/model/Models.kt", "lib/service/NoteResponder.kt", "src/runtime/NoteHttpClient.kt"]]


def jar(group, name, version):
    cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
    directory = cache / "caches/modules-2/files-2.1" / group / name / version
    return next(directory.glob(f"*/{name}-{version}.jar"))


def java():
    home = os.environ.get("JAVA_HOME")
    return str(Path(home) / "bin" / ("java.exe" if os.name == "nt" else "java")) if home else "java"


def prepare(round_no):
    WORK.mkdir(parents=True, exist_ok=True)
    earlier = {}
    for r in range(1, round_no):
        packets = read(RESULTS / f"inputs-{r}.json")
        for p in packets:
            answer = read(RESULTS / "answers" / f"{opaque(p)}.json")
            if answer["request_sha256"] != digest(p["messages"]):
                raise ValueError(f"输入摘要变化 {key(p)}")
            earlier[key(p)] = answer["raw"]
    dump(WORK / "completed.json", earlier)
    classes = WORK / "classes"
    dependencies = [classes / "debugUnitTest", classes / "debug",
                    jar("org.json", "json", "20180813"), jar("org.jetbrains.kotlin", "kotlin-stdlib", "2.0.21")]
    subprocess.run([java(), "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join(map(str, dependencies)),
                    "com.pebblepile.android.benchmark.ProfileFixture", HERE / "people.json", WORK / "completed.json",
                    str(round_no), str(BUDGET), MODEL, WORK / "next.json"], check=True)
    rows = read(WORK / "next.json")
    if round_no == 5:
        dump(RESULTS / "ingestion.json", rows)
        return
    for p in rows:
        p["blind_id"] = opaque(p)
        p["request_sha256"] = digest(p["messages"])
        p["input_codepoints"] = sum(len(m["content"]) for m in p["messages"])
    for person in read(HERE / "people.json"):
        pair = {p["arm"]: json.loads(p["messages"][1]["content"]) for p in rows if p["person"] == person["id"]}
        for form in ["raw", "compact"]:
            assert pair[form + "_general"] == pair[form + "_profile"]
            actual = [p["messages"][1]["content"] for p in rows if p["person"] == person["id"] and p["arm"].startswith(form)]
            assert actual[0] == actual[1]
        assert len(pair["raw_general"]["history"]) == len(person["notes"]) + round_no - 1
        assert len(pair["compact_general"]["history"]) < len(pair["raw_general"]["history"])
        assert all(p["note"] == person["turns"][round_no - 1] for p in pair.values())
    random.Random(SEED + round_no).shuffle(rows)
    dump(RESULTS / f"inputs-{round_no}.json", rows)


def call_reader(p):
    outfile = RESULTS / "answers" / f"{opaque(p)}.json"
    if outfile.exists():
        if read(outfile)["request_sha256"] != digest(p["messages"]):
            raise ValueError("既有回答与输入不符")
        return
    instruction, material = [m["content"] for m in p["messages"]]
    with tempfile.TemporaryDirectory(prefix="reading-") as empty:
        args = [shutil.which("codex") or "codex", "exec", "--ephemeral", "--ignore-user-config", "--ignore-rules",
                "--skip-git-repo-check", "-C", empty, "-s", "read-only", "-m", MODEL, "--json",
                "-c", 'model_reasoning_effort="low"', "-c", 'web_search="disabled"', "-c", "project_doc_max_bytes=0",
                "-c", "developer_instructions=" + json.dumps(GUARD + "\n" + instruction, ensure_ascii=False)]
        for feature in ["apps", "plugins", "memories", "shell_tool", "unified_exec", "multi_agent", "multi_agent_v2"]:
            args.extend(["--disable", feature])
        then = time.monotonic()
        proc = subprocess.run([*args, "-"], input=material.encode("utf-8"), stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE, cwd=empty, timeout=150)
    lines = proc.stdout.decode("utf-8", errors="replace").splitlines()
    events = [json.loads(s) for s in lines if s.startswith("{")]
    completed = [e["item"] for e in events if e.get("type") == "item.completed"]
    unexpected = [item.get("type") for item in completed if item.get("type") not in ("agent_message", "reasoning")]
    messages = [item["text"] for item in completed if item.get("type") == "agent_message"]
    if proc.returncode or unexpected or len(messages) != 1:
        diagnostics = [e.get("message", e.get("error", {}).get("message", "")) for e in events if e.get("type") in ("error", "turn.failed")]
        # Do not persist host logs or any credentials. Keep CLI configuration / transport failures visible.
        hint = (proc.stderr.decode("utf-8", errors="replace").splitlines() or [""])[-1]
        raise RuntimeError(f"{opaque(p)} exit={proc.returncode} items={unexpected}: {(diagnostics or [hint])[-1][:400]}")
    usage = next((e.get("usage") for e in events if e.get("type") == "turn.completed"), None)
    dump(outfile, {"blind_id": opaque(p), "request_sha256": digest(p["messages"]), "engine": MODEL,
                  "transport": "codex exec", "raw": messages[0], "usage": usage,
                  "elapsed_seconds": round(time.monotonic() - then, 2)})


def answer(round_no, parallel, limit):
    rows = read(RESULTS / f"inputs-{round_no}.json")
    pending = [p for p in rows if not (RESULTS / "answers" / f"{opaque(p)}.json").exists()]
    with concurrent.futures.ThreadPoolExecutor(max_workers=parallel) as pool:
        list(pool.map(call_reader, pending[:limit]))


def blind():
    grading = []
    for r in range(1, 5):
        for p in read(RESULTS / f"inputs-{r}.json"):
            answer = read(RESULTS / "answers" / f"{opaque(p)}.json")
            assert digest(p["messages"]) == answer["request_sha256"]
            raw = answer["raw"].strip()
            if raw.startswith("```json") and raw.endswith("```"):
                raw = raw[7:-3].strip()
            reply = json.loads(raw)["reply"] if raw.startswith("{") else raw
            grading.append({"id": opaque(p), "person": p["person"], "round": r, "reply": reply})
    random.Random(SEED).shuffle(grading)
    dump(WORK / "blind-grading.json", grading)


def main():
    cli = argparse.ArgumentParser()
    sub = cli.add_subparsers(dest="action", required=True)
    for name in ["prepare", "answer"]:
        task = sub.add_parser(name)
        task.add_argument("round", type=int)
        if name == "answer":
            task.add_argument("--parallel", type=int, default=3)
            task.add_argument("--limit", type=int, default=None)
    sub.add_parser("blind")
    sub.add_parser("freeze")
    sub.add_parser("study")
    args = cli.parse_args()
    if args.action == "prepare":
        prepare(args.round)
    elif args.action == "answer":
        answer(args.round, args.parallel, args.limit)
    elif args.action == "blind":
        blind()
    elif args.action == "study":
        for r in range(1, 5):
            prepare(r)
            answer(r, 4, None)
            print(f"round {r}: 12 responses", flush=True)
        prepare(5)
        blind()
    else:
        dump(RESULTS / "manifest.json", {"model_requested": MODEL, "reasoning": "low", "compact_budget": BUDGET,
             "full_budget": 12000, "seed": SEED, "common_transport_instruction": GUARD,
             "source_sha256": {p.relative_to(ROOT).as_posix(): digest(p.read_bytes()) for p in sources()}})


if __name__ == "__main__":
    main()
