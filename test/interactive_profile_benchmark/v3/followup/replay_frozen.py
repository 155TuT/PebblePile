"""Rebuild both drivers from the archived binaries, independently of the working Android tree."""
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile

import trial


def main():
    archive = trial.HERE / "v4-frozen.zip"
    assert trial.digest(archive.read_bytes()) == "fa29d2aa84464d8d0a2099776d6f16ac932e15802101e55a2c147d21bd74c714"
    with TemporaryDirectory(dir=trial.first.ROOT / ".build") as tmp:
        trial.first.WORK = Path(tmp) / "baseline"
        trial.WORK = Path(tmp) / "followup"
        trial.first.build("v2", None)
        app = trial.runtime("v4")[1]
        with ZipFile(archive) as z:
            for n in z.namelist():
                if n.startswith("classes/"):
                    relative = Path(n.removeprefix("classes/"))
                    assert not relative.is_absolute() and ".." not in relative.parts
                    target = app / relative
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(z.read(n))
        trial.build(None)
        for s in (1, 2, 3):
            trial.prepare(s, write=False)
        print("Frozen v2/v4 archives reproduce all 40 requests and write receipts.")


if __name__ == "__main__":
    main()
