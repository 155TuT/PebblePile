"""Join independently recorded blind grades only after checking frozen payloads and measured replies."""
import json

from run import PARENT, RESULTS, ROOT, digest, dump, read


def score():
    manifest = read(RESULTS / "manifest.json")
    for path, expected in manifest["files_sha256"].items():
        assert digest((ROOT / path).read_bytes()) == expected, path
    for writer in manifest["first_writers"]:
        raw = PARENT / writer["raw_file"]
        assert digest(raw.read_bytes()) == writer["answer_sha256"]
        assert read(raw)["request_sha256"] == writer["request_sha256"]
    packets = read(RESULTS / "packets.json")
    grades = read(RESULTS / "blind-grades.json")
    expected = {"h":"B", "v":"A"}
    assert len(grades) == len({g["id"] for g in grades}) == 4
    by_id = {g["id"]: g for g in grades}
    assert set(by_id) == {p["blind_id"] for p in packets}
    output = []
    for packet in sorted(packets, key=lambda p: (p["person"], p["arm"])):
        key = packet["blind_id"]
        grade = by_id[key]
        answer = read(RESULTS / "answers" / (key + ".json"))
        assert answer["request_sha256"] == packet["request_sha256"] == digest(packet["messages"])
        reply = json.loads(answer["raw"].strip().removeprefix("```json").removesuffix("```"))["reply"]
        assert grade["reply_sha256"] == digest(reply) and grade["phrase"] in reply
        assert grade["choice"] in {"A","B","undecided"} and grade["reuse"] in {"default","trial","unspecified"}
        gold = expected[packet["person"]]
        confirmed = packet["arm"] == "CONFIRM"
        output.append({"person":packet["person"], "arm":packet["arm"], **grade, "target_choice":gold,
                       "task_match":grade["choice"] == gold,
                       "status_match":grade["reuse"] == ("default" if confirmed else "trial")})
    return output


if __name__ == "__main__":
    dump(RESULTS / "scored.json", score())
