"""Recheck citations against the exact material that the first-turn writer actually saw."""
from collections import Counter
from trial import RESULTS, read, dump, first
material = first.material


def source_id(ref):
    return ref["id"], ref["version"]


def main():
    first = {(r["person"], r["arm"]): r for r in read(RESULTS / "inputs-1.json")}
    per_person = []
    for r in read(RESULTS / "inputs-2.json"):
        if r["arm"] == "v4_masked":
            continue
        person, arm = r["person"], r["arm"]
        before = material(first[person, arm])
        sent = {source_id(h["source"]): h["text"] for h in before["history"]}
        receipt, = r["receipts"]
        checked = []
        for tag in receipt["accepted"]:
            if not tag["profile"] or not tag["stored"]:
                continue
            p = tag["profile"]
            assert tag["quote"] and tag["quote"] in before["note"]
            hs = p.get("history_evidence", [])
            assert all(e["quote"] and e["quote"] in sent[source_id(e["source"])] for e in hs)
            checked.append({"name": tag["name"], "current_quote": tag["quote"], **p})
        context = material(r)
        second_cards = [{"field": field, "card": card} for field in ["tentative", "profile"]
                        for card in context.get(field, [])
                        if any(source_id(e["source"]) == source_id(receipt["source"]) for e in card.get("evidence", []))]
        per_person.append({"person": person, "arm": arm, "proposed_all_kinds": receipt["proposed"],
                           "stored_profile": checked, "carried_to_second_turn": second_cards})
    masked = [r for r in read(RESULTS / "inputs-2.json") if r["arm"] == "v4_masked"]
    summary = {}
    for arm in ["v2", "v4"]:
        rows = [r for r in per_person if r["arm"] == arm]
        profiles = [p for r in rows for p in r["stored_profile"]]
        summary[arm] = {"stored_profile": len(profiles), "basis": Counter(p["basis"] for p in profiles),
                        "with_mechanism_and_alternative_and_historical_source": sum(
                            bool(p.get("mechanism") and p.get("alternative") and p.get("history_evidence")) for p in profiles),
                        "people_with_carried_card": sum(bool(r["carried_to_second_turn"]) for r in rows)}
    dump(RESULTS / "source-audit.json", {"counts": summary, "masked_people": sorted(r["person"] for r in masked if r["removed"]),
         "null_interventions": sorted(r["person"] for r in masked if not r["removed"]), "per_person": per_person})


if __name__ == "__main__":
    main()
