"""Build the Lite native public-transit page from the bundled Amap Lite base."""

from pathlib import Path
import json
import zipfile


ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "assets/miums/upk/536879184_1000004.upk"
TARGET = ROOT / "assets/miums/upk/536879184_transit_lite.upk"
VERSION = 1000010


def main() -> None:
    with zipfile.ZipFile(SOURCE) as source, zipfile.ZipFile(TARGET, "w") as target:
        for item in source.infolist():
            data = source.read(item.filename)
            if item.filename == "config.json":
                config = json.loads(data.decode("utf-8-sig"))
                config["identifier"]["versionCode"] = VERSION
                config["identifier"]["version"] = "1.0.10"
                data = json.dumps(config, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
            elif item.filename == "pages/index.json":
                page = json.loads(data.decode("utf-8-sig"))
                expanded = page["template"][0]["children"][1]
                expanded["children"][1] = {
                    "type": "trailing",
                    "attr": {"category": "public-transit1"},
                    "children": [{"type": "compound", "attr": {"level": "CP1", "value": "{{metroValue}}"}}],
                }
                page["data"]["metroValue"] = {
                    "isWarning": 0,
                    "curIndex": 0,
                    "stationList": [
                        {"name": "乘车", "color": "#009DFF", "isTerminal": False, "lines": []},
                        {"name": "目的地", "color": "#009DFF", "isTerminal": True, "lines": []},
                    ],
                    "branchStationList": [],
                }
                data = json.dumps(page, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
            target.writestr(item, data)
    print(f"built {TARGET.name}: {TARGET.stat().st_size} bytes, version {VERSION}")


if __name__ == "__main__":
    main()
