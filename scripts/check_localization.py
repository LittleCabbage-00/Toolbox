#!/usr/bin/env python3
"""Verify matching English/Chinese resource keys, format arguments and new references."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET

main = Path(__file__).resolve().parents[1] / "app" / "src" / "main"
res = main / "res"

def strings(directory):
    result = {}
    for path in sorted(directory.glob("*.xml")):
        for node in ET.parse(path).getroot().findall("string"):
            key = node.attrib["name"]
            if key in result:
                raise AssertionError(f"Duplicate string {key}: {path}")
            result[key] = "".join(node.itertext())
    return result

en, zh = strings(res / "values"), strings(res / "values-zh")
assert en.keys() == zh.keys(), (en.keys() - zh.keys(), zh.keys() - en.keys())
for key, value in en.items():
    # An indexed format must use the same argument indices and types in both languages.
    pattern = r"%(\d+)\$([sdfoxebcg])"
    assert sorted(re.findall(pattern, value)) == sorted(re.findall(pattern, zh[key])), key
for path in res.rglob("*.xml"):
    ET.parse(path)
for path in (main / "java").rglob("*"):
    if path.suffix not in {".kt", ".java"}:
        continue
    for key in re.findall(r"R\.string\.(\w+)", path.read_text(encoding="utf-8")):
        if key.startswith(("l10n_", "app_language", "terminal_app_mode", "scanner_continue")):
            assert key in en, (path, key)
for path in res.rglob("*.xml"):
    for key in re.findall(r"@string/(\w+)", path.read_text(encoding="utf-8")):
        if key.startswith(("l10n_", "app_language", "terminal_app_mode", "scanner_continue")):
            assert key in en, (path, key)
print(f"Validated {len(en)} matching English/Chinese string resources, resource XML and localization references.")
