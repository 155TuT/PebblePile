"""Rebuild archived requests from stored replies with an independently compiled app. Offline."""
import argparse
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

from run import BUDGET, HERE, MODEL, ROOT, WORK, digest, jar, java, key, read


def verify(results, people, production, driver):
    earlier = {}
    matched = []
    dependencies = [driver, production, jar("org.json", "json", "20180813"),
                    jar("org.jetbrains.kotlin", "kotlin-stdlib", "2.0.21")]
    with TemporaryDirectory(dir=ROOT / ".build") as tmp:
        prefix, computed = Path(tmp) / "earlier.json", Path(tmp) / "computed.json"
        for n in range(1, 6):
            prefix.write_text(json.dumps(earlier, ensure_ascii=False), encoding="utf-8")
            subprocess.run([java(), "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join(map(str, dependencies)),
                            "com.pebblepile.android.benchmark.ProfileFixture", people, prefix, str(n),
                            str(BUDGET), MODEL, computed], check=True)
            actual = {key(r): r for r in read(computed)}
            if n == 5:
                expected = {key(r): r for r in read(results / "ingestion.json")}
                if actual != expected:
                    raise ValueError("Final write receipts differ")
                break
            expected = read(results / f"inputs-{n}.json")
            if set(actual) != {key(r) for r in expected}:
                raise ValueError(f"Unmatched pairs in round {n}")
            for row in expected:
                item = actual[key(row)]
                answer = read(results / "answers" / (row["blind_id"] + ".json"))
                if (digest(item["messages"]) != row["request_sha256"] or
                    answer["request_sha256"] != row["request_sha256"] or item["receipts"] != row["receipts"]):
                    raise ValueError(f"Replay mismatch for {key(row)}")
                earlier[key(row)] = answer["raw"]
                matched.append(row["request_sha256"])
    return {"matching_requests": len(matched), "all_write_receipts_match": True,
            "request_set_sha256": digest(sorted(matched))}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--results", type=Path, default=HERE / "results")
    parser.add_argument("--people", type=Path, default=HERE / "people.json")
    parser.add_argument("--production", type=Path, default=ROOT / "build/native/app/tmp/kotlin-classes/debug")
    parser.add_argument("--driver", type=Path, default=WORK / "classes/debugUnitTest")
    args = parser.parse_args()
    print(json.dumps(verify(args.results, args.people, args.production, args.driver), indent=2))
