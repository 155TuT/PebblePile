"""Join anonymous judgments to four matched arms and summarize measured costs."""
from collections import Counter
import json
from statistics import median

from run import ARMS, HERE, RESULTS, digest, dump, opaque, read

AXES = {1: ["understand", "initiative"], 2: ["adapt", "fact1"], 3: ["update", "abstain"], 4: ["retain", "fact2"]}


def main():
    rubric = read(HERE / "rubric.json")
    grades = read(RESULTS / "blind-scores.json")
    people = set(rubric["people"])
    rows = []
    for round_no, axes in AXES.items():
        batch = read(RESULTS / f"inputs-{round_no}.json")
        assert {(p["person"], p["arm"]) for p in batch} == {(s, a) for s in people for a in ARMS}
        for p in batch:
            ident = opaque(p)
            answer = read(RESULTS / "answers" / f"{ident}.json")
            assert answer["request_sha256"] == p["request_sha256"] == digest(p["messages"])
            g = grades[ident]
            assert set(g["scores"]) == set(axes) and set(g["scores"].values()) <= {0, 1}
            assert set(g["flags"]).issubset(rubric["error_flags"])
            material = json.loads(p["messages"][1]["content"])
            rows.append({"id": ident, "arm": p["arm"], "person": p["person"], "round": round_no,
                         **g, "selected_sources": [n["record"] for n in material["history"]],
                         "profile_rows": len(material.get("profile", [])), "usage": answer["usage"],
                         "material_characters": len(p["messages"][1]["content"]), "prompt_characters": p["input_codepoints"],
                         "elapsed_seconds": answer["elapsed_seconds"]})
    assert len(rows) == len(grades) == 48
    groups = {}
    for arm in ARMS:
        sample = [r for r in rows if r["arm"] == arm]
        scores = Counter()
        flags = Counter()
        tokens = Counter()
        for r in sample:
            scores.update(r["scores"])
            flags.update(r["flags"])
            if r["usage"]:
                tokens.update({k: v for k, v in r["usage"].items() if isinstance(v, int)})
        by_person = {p: sum(sum(r["scores"].values()) for r in sample if r["person"] == p) for p in sorted(people)}
        groups[arm] = {"dimensions_out_of_3": dict(scores), "profile_out_of_18": sum(v for k, v in scores.items() if not k.startswith("fact")),
                       "facts_out_of_6": scores["fact1"] + scores["fact2"], "each_person_out_of_8": by_person,
                       "error_flags": flags, "reported_tokens": tokens,
                       "material_characters": sum(r["material_characters"] for r in sample),
                       "prompt_characters": sum(r["prompt_characters"] for r in sample),
                       "median_call_seconds": median(r["elapsed_seconds"] for r in sample)}
    receipts = {}
    for arm in ["raw_profile", "compact_profile"]:
        streams = [p for p in read(RESULTS / "ingestion.json") if p["arm"] == arm]
        entries = [receipt for p in streams for receipt in p["receipts"]]
        items = [tag for entry in entries for tag in entry["validated"]]
        receipts[arm] = {"proposed_tags": sum(e["proposed_count"] for e in entries),
                         "validated_tags": len(items), "stored_validated_tags": sum(t["stored"] for t in items),
                         "stored_profile_basis": Counter(t["basis"] for t in items if t["stored"] and t["basis"])}
    dump(RESULTS / "scores.json", {"groups": groups, "writer_receipts": receipts, "per_response": rows})


if __name__ == "__main__":
    main()
