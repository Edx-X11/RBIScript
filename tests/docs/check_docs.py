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

# ```rbis-bare blocks are kernels: each must build with rbis build (as a Linux program, so this runs anywhere).
bare = []
for md in sorted((root / "wiki").glob("*.md")):
    text = md.read_text(encoding="utf-8")
    for m in re.finditer(r"^```rbis-bare\n(.*?)^```", text, re.S | re.M):
        bare.append((md.name, text[:m.start()].count("\n") + 2, m.group(1)))
bare_bad = 0
with tempfile.TemporaryDirectory() as tmp:
    for i, (name, line, code) in enumerate(bare):
        f = pathlib.Path(tmp) / f"k{i:03d}.rbis"
        f.write_text(code, encoding="utf-8")
        r = subprocess.run(cmd + ["build", str(f), "--target", "linux", "-o", str(f.with_suffix(""))],
                           capture_output=True, text=True, encoding="utf-8")
        if r.returncode != 0:
            bare_bad += 1
            print(f"✗ {name}:{line} (rbis build)\n{r.stderr.strip()}\n")
print(f"{len(bare) - bare_bad}/{len(bare)} bare-metal blocks build with rbis build")
sys.exit(1 if bad or bare_bad else 0)
