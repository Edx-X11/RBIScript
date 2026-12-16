#!/bin/sh
# rbis build: the bare-metal compiler. Runs everywhere Linux x86-64 runs, no QEMU needed.
#  1. every part of the subset, built as a Linux program and run, against features.out
#  2. programs that must fail, against errors.out (the messages people will see)
#  3. the code rbis makes is byte for byte what GNU as and ld make from the same assembly (when they're installed)
#  4. a Limine kernel ELF with the right shape: higher half, two segments, Limine's request markers
set -e
jar="$(cd "$(dirname "${1:-target/rbis.jar}")" && pwd)/$(basename "${1:-target/rbis.jar}")"
here="$(cd "$(dirname "$0")" && pwd)"
root="$here/../.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
rbis() { java -jar "$jar" "$@" 2>&1 | grep -v "^Picked up"; }

rbis build "$here/fixtures/features.rbis" --target linux -o "$work/features" --asm > /dev/null
"$work/features" > "$work/features.txt"
if ! diff -u "$here/fixtures/features.out" "$work/features.txt"; then echo "rbis build: features.rbis printed something else (above)."; exit 1; fi
echo "rbis build: $(wc -l < "$here/fixtures/features.out") feature checks passed."

rbis build "$here/fixtures/kernel.rbis" --target linux -o "$work/kernel-features" --asm > /dev/null
"$work/kernel-features" > "$work/kernel.txt"
if ! diff -u "$here/fixtures/kernel.out" "$work/kernel.txt"; then echo "rbis build: kernel.rbis printed something else (above)."; exit 1; fi
echo "rbis build: structs, methods, enums, match, print, tables, imports and defaults work ($(wc -l < "$here/fixtures/kernel.out") lines)."
rbis build "$here/fixtures/interrupts.rbis" -o "$work/interrupts.elf" --asm > /dev/null

(cd "$here/fixtures/errors" && for f in *.rbis; do java -jar "$jar" build "$f" --target linux -o "$work/err" 2>&1 | grep -v "^Picked up"; done) > "$work/errors.txt" || true
if ! diff -u "$here/fixtures/errors.out" "$work/errors.txt"; then echo "rbis build: an error message changed (above)."; exit 1; fi
for f in "$here"/fixtures/errors/*.rbis; do
  if java -jar "$jar" build "$f" --target linux -o "$work/err" > /dev/null 2>&1; then echo "rbis build: $f should have failed."; exit 1; fi
done
echo "rbis build: $(ls "$here"/fixtures/errors/*.rbis | wc -l) broken programs were refused with the expected messages."

rbis build "$root/examples/os/hello-kernel.rbis" --target linux -o "$work/hello" --asm > /dev/null
"$work/hello" > "$work/hello.txt"
grep -q "Hello from RBIScript!" "$work/hello.txt"
grep -q "fib(20) = 6765" "$work/hello.txt"
rbis build "$root/examples/os/hello-kernel.rbis" -o "$work/kernel.elf" --asm > /dev/null
echo "rbis build: the example kernel runs as a Linux program and builds for Limine."

if command -v as > /dev/null && command -v ld > /dev/null && command -v objcopy > /dev/null; then
  for pair in "features 0x401000" "kernel-features 0x401000" "hello 0x401000" "kernel.elf 0xffffffff80001000" "interrupts.elf 0xffffffff80001000"; do
    set -- $pair
    sh "$here/same-as-gnu.sh" "$work/$1" "$2"
  done
else
  echo "rbis build: skipped the GNU as comparison (binutils isn't installed)."
fi

python3 - "$work/kernel.elf" <<'PY'
import struct, sys
d = open(sys.argv[1], 'rb').read()
assert d[:4] == b'\x7fELF' and d[4] == 2 and struct.unpack_from('<H', d, 18)[0] == 0x3E, "not an x86-64 ELF64"
entry = struct.unpack_from('<Q', d, 24)[0]
assert entry >= 0xffffffff80000000, hex(entry)
phs = [struct.unpack_from('<IIQQQQQQ', d, 64 + 56 * i) for i in range(struct.unpack_from('<H', d, 56)[0])]
loads = [p for p in phs if p[0] == 1]
assert [p[1] for p in loads] == [5, 6], "want a read+run and a read+write segment"
for p in loads:
    assert p[3] >= 0xffffffff80000000 and p[3] % 0x1000 == p[2] % 0x1000
    assert p[2] + p[5] <= len(d) and p[6] >= p[5]
for name, magic in [("requests start", 0xf6b8f4b39de7d1ae), ("base revision", 0xf9562b2d5c95a6c8),
                    ("framebuffer request", 0x9d5827dcd881dd75), ("requests end", 0xadc0e0531bb10d03)]:
    i = d.find(struct.pack('<Q', magic))
    assert i >= loads[1][2] and i % 8 == 0, name
print("rbis build: the Limine kernel has the right shape (entry %#x)." % entry)
PY
if command -v nm > /dev/null && [ -f "$work/interrupts.elf.gnu" ]; then
  python3 - "$work/interrupts.elf.gnu" <<'PY'
import subprocess, sys
out = subprocess.run(['nm', sys.argv[1]], capture_output=True, text=True).stdout
a = {l.split()[2]: int(l.split()[0], 16) for l in out.splitlines() if 'isr_stub_' in l}
base = a['isr_stub_0']
assert base % 16 == 0 and all(a[f'isr_stub_{v}'] == base + 16 * v for v in range(256)), "interrupt stubs aren't 16 bytes apart"
print("rbis build: the 256 interrupt stubs sit 16 bytes apart, as interrupts_init expects.")
PY
fi
