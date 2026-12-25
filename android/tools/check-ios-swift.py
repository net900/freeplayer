#!/usr/bin/env python3
"""Device-free iOS static checks available on Windows/Linux.

Parses every Swift file with tree-sitter (when installed), validates the
Info.plist and AccentColor asset JSON, and verifies key Info.plist invariants.
A syntax pass is not a replacement for Xcode type-checking or a device run.
"""
from __future__ import annotations

import glob
import json
import plistlib
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
IOS = ROOT / "ios"
PLIST = IOS / "FreePlayerMini-Info.plist"
ACCENT = IOS / "FreePlayerMini/Resources/Assets.xcassets/AccentColor.colorset/Contents.json"


def main() -> int:
    failures: list[str] = []
    files = sorted(glob.glob(str(IOS / "FreePlayerMini/**/*.swift"), recursive=True))
    files += sorted(glob.glob(str(IOS / "Tests/**/*.swift"), recursive=True))
    if not files:
        failures.append("no Swift files found")
        print("FAIL: no Swift files found")
        return 1

    try:
        from tree_sitter import Language, Parser
        import tree_sitter_swift as ts

        parser = Parser(Language(ts.language()))
    except Exception as exc:  # pragma: no cover - tooling optional
        parser = None
        print(f"tree-sitter unavailable: {exc!r} (install tree_sitter==0.27 tree_sitter_swift)")
        failures.append("tree-sitter unavailable")

    parse_errors: list[str] = []
    if parser is not None:
        for path in files:
            source = Path(path).read_bytes()
            if parser.parse(source).root_node.has_error:
                parse_errors.append(str(Path(path).relative_to(ROOT)))
    if parse_errors:
        failures.extend(f"parse error: {p}" for p in parse_errors)
        print("Swift parse errors:")
        for p in parse_errors:
            print("  " + p)
    else:
        print(f"Swift files: {len(files)} parsed, 0 errors")

    try:
        plist = plistlib.loads(PLIST.read_bytes())
        print(f"Info.plist: {len(plist)} keys")
        if plist.get("UIBackgroundModes") != ["audio"]:
            failures.append("UIBackgroundModes must be ['audio']")
        if "CFBundleURLTypes" in plist:
            failures.append("unused CFBundleURLTypes must stay removed")
        if not plist.get("NSPhotoLibraryAddUsageDescription"):
            failures.append("NSPhotoLibraryAddUsageDescription missing")
    except Exception as exc:
        failures.append(f"Info.plist: {exc}")
        print(f"Info.plist FAIL: {exc}")

    try:
        accent = json.loads(ACCENT.read_text(encoding="utf-8"))
        if not accent.get("colors"):
            failures.append("AccentColor has no colors")
        else:
            print("AccentColor: valid JSON")
    except Exception as exc:
        failures.append(f"AccentColor: {exc}")
        print(f"AccentColor FAIL: {exc}")

    if failures:
        print("FAIL:")
        for item in failures:
            print("  - " + item)
        return 1
    print("OK (syntax/plist/asset checks only; Xcode build still required on macOS)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
