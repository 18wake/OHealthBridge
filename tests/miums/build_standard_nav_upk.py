"""Build a Standard ULE navigation prototype on top of the project's working template syntax.

The original OPPO navigation UPK is used only for its metadata, icons and image resources.
pages/index.json is replaced with the classList/CSS node format accepted by the Standard
Flutter renderer (validated with analysis/mod/assets/todaystep.upk).
"""
from pathlib import Path
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / "assets/miums/upk/536879184_1000004.upk"
OUT = ROOT / "assets/miums/upk/536879184_standard_custom.upk"


def template():
    return {
        "template": [{
            "type": "card-template",
            "attr": {"entry": "desktop"},
            "children": [{
                "type": "stack",
                "attr": {},
                "classList": ["container"],
                "children": [
                    {"type": "image", "attr": {"src": "{{navigation_icon}}"},
                     "classList": ["turn-icon"]},
                    {"type": "text", "attr": {"value": "{{primaryInfo}}"},
                     "classList": ["primary"]},
                    {"type": "text", "attr": {"value": "{{secondaryInfo}}"},
                     "classList": ["secondary"]},
                    {"type": "progress",
                     "attr": {"type": "ring", "percent": "{{percent}}"},
                     "classList": ["route-progress"]},
                    {"type": "text", "attr": {"value": "{{rightInfo}}"},
                     "classList": ["right"]},
                ],
            }],
        }],
        "data": {
            "navigation_icon": "assets/images/fnt_action0.png",
            "primaryInfo": "准备导航",
            "secondaryInfo": "高德导航",
            "rightInfo": "",
            "percent": 0,
        },
        "actions": {},
        "styles": {
            ".container": {
                "width": "100%", "height": "100%", "position": "relative",
                "backgroundColor": "#10213A",
            },
            ".turn-icon": {
                "width": "52px", "height": "52px", "position": "absolute",
                "left": "22px", "top": "25px",
            },
            ".primary": {
                "position": "absolute", "left": "94px", "top": "22px",
                "width": "154px", "height": "38px", "fontSize": "25px",
                "lineHeight": "36px", "fontWeight": "600", "color": "#FFFFFF",
                "overflow": "hidden",
            },
            ".secondary": {
                "position": "absolute", "left": "94px", "top": "64px",
                "width": "154px", "height": "24px", "fontSize": "14px",
                "lineHeight": "22px", "fontWeight": "400",
                "color": "rgba(255,255,255,0.72)", "overflow": "hidden",
            },
            ".route-progress": {
                "width": "46px", "height": "46px", "position": "absolute",
                "right": "25px", "top": "19px", "color": "#43D6FF",
                "backgroundColor": "rgba(255,255,255,0)", "strokeWidth": "4px",
            },
            ".right": {
                "position": "absolute", "right": "20px", "top": "69px",
                "width": "72px", "height": "24px", "fontSize": "13px",
                "lineHeight": "22px", "fontWeight": "500", "textAlign": "center",
                "color": "#8DE8FF",
            },
            "@MEDIA": [
                {
                    "condition": "(aspect-ratio:1*2)",
                    ".container": {},
                },
                {
                    "condition": "(dark-mode:true)",
                    ".container": {"backgroundColor": "#10213A"},
                },
            ],
        },
        "apiVersion": {},
    }


def main():
    destination = Path(sys.argv[1]) if len(sys.argv) > 1 else OUT
    payload = template()
    import json
    encoded = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    with zipfile.ZipFile(BASE) as source, zipfile.ZipFile(
            destination, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as target:
        resources = {
            "assets/res/phone.json": "assets/res/default.json",
            "assets/res/xxhdpi.json": "assets/res/default.json",
            "assets/res/phone-xxhdpi.json": "assets/res/default.json",
            "assets/res/dark-default.json": "assets/res/dark.json",
            "assets/res/phone-dark.json": "assets/res/dark.json",
            "assets/res/dark-xxhdpi.json": "assets/res/dark.json",
            "assets/res/phone-dark-xxhdpi.json": "assets/res/dark.json",
        }
        for info in sorted(source.infolist(), key=lambda item: item.filename):
            if info.is_dir():
                continue
            data = encoded if info.filename == "pages/index.json" else source.read(info)
            clone = zipfile.ZipInfo(info.filename, (2025, 1, 1, 0, 0, 0))
            clone.compress_type = zipfile.ZIP_DEFLATED
            clone.external_attr = 0o644 << 16
            target.writestr(clone, data)
        for alias, original in resources.items():
            clone = zipfile.ZipInfo(alias, (2025, 1, 1, 0, 0, 0))
            clone.compress_type = zipfile.ZIP_DEFLATED
            clone.external_attr = 0o644 << 16
            target.writestr(clone, source.read(original))
    print(destination, destination.stat().st_size)


if __name__ == "__main__":
    main()
