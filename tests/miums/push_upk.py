"""Push a captured Standard UPK into the virtual UMS Provider without rebuilding the module.

Usage:
  python push_upk.py path/to/template.upk
  python push_upk.py path/to/template.upk --version 1000005
  python push_upk.py --clear
"""
from __future__ import annotations

import argparse
import base64
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile


URI = "content://com.oplus.pantanal.ums.statictis"


def upk_version(path: Path) -> int:
    try:
        with zipfile.ZipFile(path) as archive:
            config = json.loads(archive.read("config.json").decode("utf-8-sig"))
        value = config.get("identifier", {}).get("versionCode")
        if isinstance(value, (int, float)) and int(value) > 0:
            return int(value)
    except Exception:
        pass
    return 0


def run(args: list[str]) -> subprocess.CompletedProcess[str]:
    return subprocess.run(args, check=False, text=True, capture_output=True)


def check_result(proc: subprocess.CompletedProcess[str]) -> int:
    print(proc.stdout.strip() or proc.stderr.strip())
    return proc.returncode or (0 if "result=true" in proc.stdout else 1)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("upk", nargs="?", type=Path)
    parser.add_argument("--version", type=int, default=0)
    parser.add_argument("--clear", action="store_true")
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL", ""))
    args = parser.parse_args()

    adb = ["adb"]
    if args.serial:
        adb += ["-s", args.serial]

    if args.clear:
        proc = run(adb + ["shell", f"content call --uri {URI} --method miumsClearUpk"])
        return check_result(proc)

    if args.upk is None or not args.upk.is_file():
        parser.error("需要提供有效的 UPK 文件，或使用 --clear")
    data = args.upk.read_bytes()
    if not data.startswith(b"PK"):
        parser.error("文件不是 ZIP/UPK")
    with zipfile.ZipFile(args.upk) as archive:
        if "pages/index.json" not in archive.namelist():
            parser.error("UPK 缺少 pages/index.json")

    version = args.version or max(1000005, upk_version(args.upk))
    if version == 1000004 or not 0 < version <= 2147483647:
        parser.error("版本号须为正整数，且不能使用内置版本 1000004")
    payload = json.dumps({
        "version": version,
        "data": base64.b64encode(data).decode("ascii"),
    }, separators=(",", ":")).encode("ascii")

    with tempfile.TemporaryDirectory(prefix="miums-upk-") as temp:
        local = Path(temp) / "miums_upk_arg.json"
        local.write_bytes(payload)
        remote = f"/data/local/tmp/miums_upk_{os.getpid()}.json"
        pushed = run(adb + ["push", str(local), remote])
        if pushed.returncode != 0:
            print(pushed.stderr.strip() or pushed.stdout.strip(), file=sys.stderr)
            return pushed.returncode
        command = (
            f"content call --uri {URI} --method miumsSetUpk "
            f"--arg \"$(cat {remote})\""
        )
        try:
            return check_result(run(adb + ["shell", command]))
        finally:
            run(adb + ["shell", "rm", "-f", remote])


if __name__ == "__main__":
    raise SystemExit(main())
