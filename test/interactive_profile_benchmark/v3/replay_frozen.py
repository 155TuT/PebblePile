"""Replay the v2 versus v3 archive in a fresh private build directory, without the current app."""
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile

import experiment


def main():
    archive = experiment.HERE / "v3-frozen.zip"
    assert experiment.digest(archive.read_bytes()) == "f4cd6dd0e1d9dc694280448beecbbf05212eb508b91b0978426fa2eafb9cecaf"
    with TemporaryDirectory(dir=experiment.ROOT / ".build") as tmp:
        experiment.WORK = Path(tmp)
        experiment.build("v2", None)
        out = experiment.runtime("v3")[1]
        with ZipFile(archive) as z:
            for name in z.namelist():
                if name.startswith("classes/"):
                    relative = Path(name.removeprefix("classes/"))
                    assert not relative.is_absolute() and ".." not in relative.parts
                    target = out / relative
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(z.read(name))
        experiment.build("v3", None)
        for stage in (1, 2, 3):
            experiment.prepare(stage, write=False)
        print("Both archived production binaries reproduced all 40 requests and local write receipts.")


if __name__ == "__main__":
    main()
