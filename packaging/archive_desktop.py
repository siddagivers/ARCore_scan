"""Bundle the self-tested application with its notices for distribution."""
import shutil
import sys
import sysconfig
import tomllib
from pathlib import Path


def main():
    root = Path(__file__).resolve().parents[1]
    app = root / "dist" / "ARCoreScan"
    version = tomllib.loads((root / "pyproject.toml").read_text())["project"]["version"]
    for name in ("README.md", "LICENSE", "THIRD_PARTY_NOTICES.md"):
        shutil.copy2(root / name, app / name)
    site = Path(sysconfig.get_paths()["purelib"])
    for metadata in site.glob("*.dist-info"):
        for path in metadata.rglob("*"):
            rel = path.relative_to(metadata)
            if path.is_file() and any(word in str(rel).lower() for word in ("license", "copying", "notice")):
                target = app / "third-party-licenses" / metadata.name / rel
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(path, target)
    platform, extension = ("windows", "zip") if sys.platform == "win32" else ("linux", "gztar")
    archive = root / "dist" / f"ARCoreScan-{version}-{platform}-x64"
    print(shutil.make_archive(str(archive), extension, app.parent, app.name))


if __name__ == "__main__":
    main()
