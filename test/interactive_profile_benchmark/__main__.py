"""Verify the current Android profile algorithm and its frozen transfer benchmark."""
import argparse
import hashlib
import json
import subprocess
import sys
from pathlib import Path


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def check_file(path, expected):
    data = path.read_bytes()
    if path.suffix == ".zip":
        valid = sha256(data) == expected
    else:
        # The original run used mixed Windows/Unix checkouts. Only line endings may differ.
        lf = data.replace(b"\r\n", b"\n")
        valid = expected in (sha256(lf), sha256(lf.replace(b"\n", b"\r\n")))
    if not valid:
        raise ValueError(f"Frozen file changed: {path.relative_to(ROOT)}")


def verify(lock, study):
    for name, expected in lock["files"].items():
        check_file(HERE / name, expected)
    results = study / "results"
    manifest = read(results / "manifest.json")
    for name, expected in manifest["file_sha256"].items():
        check_file(ROOT / name, expected)

    # Include each result name so a deleted, renamed or added answer also changes the digest.
    result_hash = hashlib.sha256()
    for path in sorted(results.rglob("*.json"), key=lambda p: p.relative_to(results).as_posix()):
        name = path.relative_to(results).as_posix().encode("utf-8")
        data = path.read_bytes().replace(b"\r\n", b"\n")
        result_hash.update(name + b"\0" + hashlib.sha256(data).digest())
    if result_hash.hexdigest() != lock["results_sha256"]:
        raise ValueError(f"Frozen inputs, answers, scores or write receipts changed: {results.relative_to(ROOT)}")

    config = read(study / "preregistration.json")
    answers = list((results / "answers").glob("*.json"))
    current = {r["version"] for r in read(results / "inputs-1.json") if r["arm"] == lock["arm"]}
    if current != {lock["algorithm"]} or len(answers) != config["calls"]:
        raise ValueError("Frozen request version or answer count disagrees with the lock.")
    print(f"{lock['algorithm']} verified: {config['subjects']} people, {config['stages']} turns, "
          f"{len(answers)} archived answers; {manifest['model']} ({manifest['effort']}).", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", nargs="?", default="verify", choices=("verify", "replay"),
                        help="check source/data integrity (default), or also rebuild all JVM requests offline")
    args = parser.parse_args()
    lock = read(HERE / "current.json")
    study = HERE / lock["study"]
    verify(lock, study)
    if args.action == "replay":
        (ROOT / ".build").mkdir(exist_ok=True)
        subprocess.run([sys.executable, "-B", study / "replay_frozen.py"], check=True)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
