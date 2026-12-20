#!/usr/bin/env python3
"""Fail CI if the Worker advertises Android tools without app-side handlers."""
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
worker = (ROOT / "backend" / "worker.js").read_text(encoding="utf-8")
activity = (ROOT / "app/src/main/java/com/jarvis/assistant/MainActivity.kt").read_text(encoding="utf-8")

start = worker.find("const ANDROID_TOOLS = [")
end = worker.find("const ANDROID_TOOL_NAMES", start)
if start < 0 or end < 0:
    sys.exit("Could not locate the Android tool declaration block in backend/worker.js")

tool_block = worker[start:end]
declared = re.findall(r'name:\s*"([a-z][a-z0-9_]*)"', tool_block)
handled = re.findall(r'^\s*"([a-z][a-z0-9_]*)"\s*->', activity, re.MULTILINE)

duplicates = sorted({name for name in declared if declared.count(name) > 1})
missing = sorted(set(declared) - set(handled))
if duplicates or missing:
    if duplicates:
        print("Duplicate Worker tool declarations:", ", ".join(duplicates))
    if missing:
        print("Worker tools without MainActivity handlers:", ", ".join(missing))
    sys.exit(1)

print(f"Android tool contract verified: {len(set(declared))} Worker tools have app-side handlers.")
