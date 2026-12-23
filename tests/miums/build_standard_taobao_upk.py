"""Build the independent Standard Taobao flash-buy (536899035) UPK.

The service identity, resources and notification entry stay Taobao-only.  The
desktop page follows the classList/CSS Standard Flutter structure validated for
navigation, with Taobao status/time/progress fields instead of navigation
labels or icons.
"""
from pathlib import Path
import json
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / "assets/miums/upk/536899035_taobao.upk"
VERSION_CODE = 1000001
VERSION_NAME = "1.0.1"


def page():
    return {
        "template": [{
            "type": "card-template",
            "attr": {"entry": "desktop"},
            "children": [{
                "type": "stack",
                "attr": {},
                "classList": ["container"],
                "children": [
                    {"type": "image", "attr": {"src": "{{logo}}"},
                     "classList": ["logo"]},
                    {"type": "text", "attr": {"value": "{{status}}"},
                     "classList": ["status"]},
                    {"type": "text", "attr": {"value": "{{title}}"},
                     "classList": ["primary"]},
                    {"type": "text", "attr": {"value": "{{subtitle}}"},
                     "classList": ["secondary"]},
                    {"type": "text", "attr": {"value": "{{etaText}}"},
                     "classList": ["eta"]},
                    {"type": "text", "attr": {"value": "{{brandName}}"},
                     "classList": ["progress-text"]},
                ],
            }],
        }],
        "data": {
            "logo": "assets/images/logo.png",
            "title": "",
            "subtitle": "",
            "brandName": "",
            "status": "",
            "eta": "",
            "etaText": "",
            "progress": -1,
            "progressText": "",
            "ended": False,
            "detail": "",
            "primaryInfo": "",
            "secondaryInfo": "",
        },
        "actions": {},
        "styles": {
            ".container": {
                "width": "100%", "height": "100%", "position": "relative",
                "backgroundColor": "#311B12",
            },
            ".logo": {
                "width": "20px", "height": "20px", "position": "absolute",
                "left": "16px", "top": "12px",
            },
            ".status": {
                "position": "absolute", "left": "42px", "top": "12px",
                "width": "30%", "height": "20px", "fontSize": "14px",
                "lineHeight": "20px", "fontWeight": "500", "color": "#FFAC69",
                "overflow": "hidden",
            },
            ".primary": {
                "position": "absolute", "left": "16px", "top": "37px",
                "width": "88%", "height": "29px", "fontSize": "21px",
                "lineHeight": "28px", "fontWeight": "600", "color": "#FFFFFF",
                "overflow": "hidden",
            },
            ".secondary": {
                "position": "absolute", "left": "16px", "top": "69px",
                "width": "88%", "height": "40px", "fontSize": "14px",
                "lineHeight": "20px", "fontWeight": "400",
                "color": "rgba(255,255,255,0.85)", "overflow": "hidden",
            },
            ".eta": {
                "position": "absolute", "right": "62px", "top": "12px",
                "width": "34%", "height": "20px", "fontSize": "13px",
                "lineHeight": "20px", "textAlign": "right", "color": "#FFFFFF",
                "overflow": "hidden",
            },
            ".progress-text": {
                "position": "absolute", "right": "14px", "top": "12px",
                "width": "44px", "height": "20px", "fontSize": "14px",
                "lineHeight": "20px", "textAlign": "right", "color": "#FFAC69",
                "overflow": "hidden",
            },
            "@MEDIA": [
                {"condition": "(aspect-ratio:1*2)", ".container": {}},
                {"condition": "(dark-mode:true)", ".container": {"backgroundColor": "#311B12"}},
            ],
        },
        "apiVersion": {},
    }


def main():
    destination = Path(sys.argv[1]) if len(sys.argv) > 1 else BASE
    with zipfile.ZipFile(BASE, "r") as source:
        entries = {info.filename: source.read(info) for info in source.infolist()
                   if not info.is_dir()}
    config = json.loads(entries["config.json"].decode("utf-8"))
    config["identifier"]["version"] = VERSION_NAME
    config["identifier"]["versionCode"] = VERSION_CODE
    entries["config.json"] = (json.dumps(config, ensure_ascii=False, indent=2)
                              + "\n").encode("utf-8")
    entries["pages/index.json"] = json.dumps(
        page(), ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    for alias, original in {
        "assets/res/phone.json": "assets/res/default.json",
        "assets/res/xxhdpi.json": "assets/res/default.json",
        "assets/res/phone-xxhdpi.json": "assets/res/default.json",
        "assets/res/dark-default.json": "assets/res/dark.json",
        "assets/res/phone-dark.json": "assets/res/dark.json",
        "assets/res/dark-xxhdpi.json": "assets/res/dark.json",
        "assets/res/phone-dark-xxhdpi.json": "assets/res/dark.json",
    }.items():
        if original in entries:
            entries[alias] = entries[original]
    with zipfile.ZipFile(destination, "w", compression=zipfile.ZIP_DEFLATED,
                         compresslevel=9) as target:
        for name in sorted(entries):
            clone = zipfile.ZipInfo(name, (2025, 1, 1, 0, 0, 0))
            clone.compress_type = zipfile.ZIP_DEFLATED
            clone.external_attr = 0o644 << 16
            target.writestr(clone, entries[name])
    print(destination, destination.stat().st_size)


if __name__ == "__main__":
    main()
