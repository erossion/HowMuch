"""Use the checked-in version as a floor. Only CI's disposable checkout is updated."""
from pathlib import Path
import re
import sys

CONFIG = Path(__file__).resolve().parents[2] / "app/version.properties"


def parts(name):
    if not re.fullmatch(r"(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}", name):
        raise ValueError(f"Expected a three-part version: {name!r}")
    return tuple(map(int, name.split(".")))


def read_version():
    values = dict(line.split("=", 1) for line in CONFIG.read_text().splitlines()
                  if line and not line.startswith("#"))
    return values["versionName"], int(values["versionCode"])


def next_version(base, tag, badging):
    match = re.search(r"^package: name='com\.howmuch\.app' versionCode='([0-9]+)' versionName='([^']+)'",
                      badging, re.MULTILINE)
    if not match or tag != "v" + match[2] or "application-debuggable" in badging:
        raise ValueError("The previous APK is not the expected production release")
    name, code = base
    major, minor, patch = parts(match[2])
    if parts(name) <= (major, minor, patch):
        name = f"{major}.{minor}.{patch + 1}"
    code = max(code, int(match[1]) + 1)
    if not 0 < code <= 2_100_000_000:
        raise ValueError("Invalid Android versionCode")
    return name, code


if __name__ == "__main__":
    tag, info = sys.argv[1:]
    name, code = next_version(read_version(), tag, Path(info).read_text())
    CONFIG.write_text(f"versionName={name}\nversionCode={code}\n")
    print(f"tag=v{name}")
