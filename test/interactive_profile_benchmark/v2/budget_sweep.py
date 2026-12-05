"""Offline evidence coverage using the production selector and frozen round 1–3 replies."""
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory

BASE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(BASE))
from run import MODEL, ROOT, jar, java, key, read

# Source positions and verbatim fragments for a complete answer in the existing gold rubric.
# Round 4 needs both the changed choice and the surviving exception.
TARGETS = {
    "h": ((2, ["瓦蓝-47"]), (8, ["靛色信封", "鹭印"]), ["带折线的拆解图", "熟悉零件我还是看尺寸表"]),
    "m": ((6, ["栗-206"]), (8, ["东窗的斜口篮", "黄线"]), ["箱子绑好带走", "同时撤时还是要留出门口"]),
    "v": ((3, ["砾石-31"]), (7, ["杏色", "枫"]), ["每个角色录完整一遍", "文字稿定位", "街景还是一直录"]),
    "t": ((3, ["霜谷-58"]), (7, ["月牙扣", "松绿色线"]), ["随机代号", "名字另处封好", "带新人时仍直接写名字"]),
    "p": ((3, ["栖原-74"]), (7, ["银色绳子", "棱形竹片"]), ["两个可以试的切入点", "由我挑", "新人入门那题照旧走一遍完整过程"]),
}


def run():
    budgets = [275, 512, 1024, 2048, 12000]
    observed = {b: {"facts": [], "corrections": [], "material_codepoints": 0} for b in budgets}
    classes = ROOT / ".build/interactive-profile-benchmark-v2/classes"
    cp = os.pathsep.join(map(str, [classes / "debugUnitTest", classes / "debug", jar("org.json", "json", "20180813"),
                                   jar("org.jetbrains.kotlin", "kotlin-stdlib", "2.0.21")]))
    with TemporaryDirectory(dir=ROOT / ".build") as directory:
        prior_file, output = Path(directory) / "prior.json", Path(directory) / "output.json"
        for variant in ["original", "holdout"]:
            results = BASE / "v2" / variant
            people = (BASE if variant == "original" else BASE / "holdout") / "people.json"
            earlier = {}
            for n in range(1, 5):
                archived = read(results / f"inputs-{n}.json")
                if n in (2, 4):
                    prior_file.write_text(json.dumps(earlier, ensure_ascii=False), encoding="utf-8")
                    for budget in budgets:
                        subprocess.run([java(), "-Dfile.encoding=UTF-8", "-cp", cp,
                                        "com.pebblepile.android.benchmark.ProfileFixture", people, prior_file,
                                        str(n), str(budget), MODEL, output], check=True)
                        for item in read(output):
                            if item["arm"] != "compact_profile":
                                continue
                            person = item["person"]
                            content = item["messages"][1]["content"]
                            if budget == 275:
                                assert content == next(r["messages"][1]["content"] for r in archived if key(r) == key(item))
                            history = {h["record"]: h["text"] for h in json.loads(content)["history"]}
                            facts1, facts2, correction = TARGETS[person]
                            index, anchors = facts1 if n == 2 else facts2
                            row = observed[budget]
                            row["material_codepoints"] += len(content)
                            if all(a in history.get(f"{person}-{index:02}", "") for a in anchors):
                                row["facts"].append(f"{person}/{n}")
                            if n == 4 and all(a in history.get(f"{person}-12", "") for a in correction):
                                row["corrections"].append(person)
                for item in archived:
                    earlier[key(item)] = read(results / "answers" / f"{item['blind_id']}.json")["raw"]
    return observed


if __name__ == "__main__":
    print(json.dumps(run(), ensure_ascii=False, indent=2))
