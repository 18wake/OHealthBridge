"""Inspect a captured OPPO/Amap native payload and optionally make a Provider state file.

The default output only prints field names, types and sizes. Add --show-values when
working locally with non-sensitive test data.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path


def describe(value, depth=0, show_values=False):
    if value is None:
        return "null"
    if isinstance(value, bool):
        return "bool"
    if isinstance(value, int):
        return "int"
    if isinstance(value, float):
        return "float"
    if isinstance(value, str):
        suffix = ""
        if show_values and len(value) <= 80:
            suffix = f" = {value!r}"
        return f"str[{len(value)}]{suffix}"
    if isinstance(value, list):
        return f"list[{len(value)}]"
    if isinstance(value, dict):
        return f"object{{{len(value)}}}"
    return type(value).__name__


def print_shape(value, name="$", depth=0, max_depth=5, show_values=False):
    indent = "  " * depth
    print(f"{indent}{name}: {describe(value, depth, show_values)}")
    if depth >= max_depth:
        return
    if isinstance(value, dict):
        for key in value:
            print_shape(value[key], str(key), depth + 1, max_depth, show_values)
    elif isinstance(value, list) and value:
        print_shape(value[0], "[0]", depth + 1, max_depth, show_values)


def state_document(root: dict, wrap_ui: bool) -> dict:
    if wrap_ui:
        options = {
            "pageId": "pages/index",
            "isMilestone": True,
            "requestHideStatusBar": False,
            "importance": 4,
            "dataSourcePkgName": "com.autonavi.minimap",
            "remind_type": 0,
            "should_focus": False,
            "focus_timestamp": 0,
        }
        ui_root = {"timestamp": 0, "options": options, "ui_data": root}
    else:
        ui_root = root
    return {"active": True, "uiData": json.dumps(ui_root, ensure_ascii=False, separators=(",", ":"))}


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("input", type=Path)
    parser.add_argument("--max-depth", type=int, default=5)
    parser.add_argument("--show-values", action="store_true")
    parser.add_argument("--state-out", type=Path)
    parser.add_argument("--wrap-ui", action="store_true",
                        help="把输入 JSON 当作 ui_data 包装成 Provider state")
    args = parser.parse_args()
    value = json.loads(args.input.read_text(encoding="utf-8-sig"))
    print_shape(value, max_depth=args.max_depth, show_values=args.show_values)
    if args.state_out:
        if not isinstance(value, dict):
            raise SystemExit("只有 JSON 对象可以转换成 Provider state")
        if not args.wrap_ui and not ("options" in value and "ui_data" in value):
            raise SystemExit("输入不是完整 UIData；请确认后再加 --wrap-ui")
        state = state_document(value, args.wrap_ui)
        args.state_out.write_text(json.dumps(state, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
        print(f"state written: {args.state_out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
