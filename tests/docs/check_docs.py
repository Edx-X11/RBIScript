#!/usr/bin/env python3
"""Every ```rbis block in the wiki must pass `rbis check`, so the docs can't drift from the language.

A block that's a deliberate fragment (or shows a mistake) is written ```rbis-fragment instead; the site still
highlights it. Usage: check_docs.py java -jar target/rbis.jar
"""
import re, subprocess, sys, tempfile, pathlib

cmd = sys.argv[1:] or ["rbis"]
root = pathlib.Path(__file__).resolve().parents[2]
blocks = []
for md in sorted((root / "wiki").glob("*.md")):
    text = md.read_text(encoding="utf-8")
    for m in re.finditer(r"^```rbis\n(.*?)^```", text, re.S | re.M):
        line = text[:m.start()].count("\n") + 2
        blocks.append((md.name, line, m.group(1)))

bad = 0
with tempfile.TemporaryDirectory() as tmp:
    files = []
    for i, (name, line, code) in enumerate(blocks):
        f = pathlib.Path(tmp) / f"b{i:04d}.rbis"
        f.write_text(code, encoding="utf-8")
        files.append(f)
    out = subprocess.run(cmd + ["--no-color", "check"] + [str(f) for f in files], capture_output=True, text=True,
                         encoding="utf-8")
    text = out.stdout + out.stderr
    for i, (name, line, code) in enumerate(blocks):
        fname = files[i].name
        if re.search(rf"✗ .*{fname}|── \w+ in {fname}", text):
            bad += 1
            msg = re.search(rf"(── \w+ in {fname}.*?)(?=\n── |\n✓ |\n✗ |\Z)", text, re.S)
            print(f"✗ {name}:{line}\n{msg.group(1) if msg else ''}\n")
print(f"{len(blocks) - bad}/{len(blocks)} wiki code blocks pass rbis check")
sys.exit(1 if bad else 0)
