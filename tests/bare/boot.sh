#!/bin/sh
# Boots a kernel written in RBIScript in QEMU, the way a real PC would: through Limine, on BIOS and on UEFI.
# Then checks the Secure Boot path: a signed image still boots, its loader carries a valid signature, and a kernel
# swapped in afterwards is refused because it no longer matches the hash in the config.
# Needs: qemu-system-x86_64, xorriso, OVMF, mtools, sbsigntool, openssl, and Limine's files in $LIMINE_DIR.
set -e
jar="$(cd "$(dirname "${1:-target/rbis.jar}")" && pwd)/$(basename "${1:-target/rbis.jar}")"
here="$(cd "$(dirname "$0")" && pwd)"
root="$here/../.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
rbis() { java -jar "$jar" "$@" 2>&1 | grep -v "^Picked up"; }

ovmf=""
for f in /usr/share/ovmf/OVMF.fd /usr/share/OVMF/OVMF.fd /usr/share/qemu/OVMF.fd; do [ -f "$f" ] && ovmf="$f" && break; done
[ -n "$ovmf" ] || { echo "boot test: no OVMF firmware found"; exit 1; }

# boot ISO LOG [UEFI [SECONDS]]: runs QEMU until the kernel says it's halting (or the time is up), serial port into LOG
boot() {
  set -- "$1" "$2" "${3:-}" "${4:-150}"
  if [ "$3" = uefi ]; then firmware="-bios $ovmf"; else firmware=""; fi
  qemu-system-x86_64 -M q35 -m 256M -cdrom "$1" -boot d -serial "file:$2" -display none -no-reboot $firmware &
  pid=$!
  i=0
  while [ $i -lt "$4" ]; do
    grep -q "Halting" "$2" 2>/dev/null && break
    kill -0 $pid 2>/dev/null || break
    sleep 1
    i=$((i + 1))
  done
  kill $pid 2>/dev/null || true
  wait $pid 2>/dev/null || true
}

expect() { # LOG WHAT
  for line in "Hello from RBIScript!" "fib(20) = 6765" "Screen: " "All done. Halting."; do
    if ! grep -q "$line" "$1"; then echo "boot test ($2): the serial port never said '$line'. It said:"; cat "$1"; exit 1; fi
  done
  echo "boot test: the RBIScript kernel booted on $2: $(grep "Screen:" "$1" | tr -d '\r')"
}

cd "$work"
rbis build "$root/examples/os/hello-kernel.rbis" -o kernel.elf --iso
boot kernel.iso bios.log
expect bios.log "BIOS"
boot kernel.iso uefi.log uefi
expect uefi.log "UEFI"

# Interrupts: a breakpoint is caught and the kernel carries on; a page fault is caught with its address
rbis build "$here/fixtures/interrupts.rbis" -o interrupts.elf --iso > /dev/null
for mode in bios uefi; do
  boot interrupts.iso "int-$mode.log" "$mode"
  for line in "[PASS] int3 caught" "back after int3: 1" "[PASS] page fault (vector 14" "at address 16" "hhdm: true" "usable memory over 1 MiB: true"; do
    if ! grep -qF "$line" "int-$mode.log"; then echo "boot test (interrupts, $mode): the serial port never said '$line'. It said:"; cat "int-$mode.log"; exit 1; fi
  done
  if grep -q "FAIL" "int-$mode.log"; then cat "int-$mode.log"; exit 1; fi
done
echo "boot test: interrupts work on BIOS and UEFI (breakpoint caught and resumed, page fault caught at its address)."

# Modules: files on the image that Limine loads into memory for the kernel
printf 'Hello from a module!\n\0' > a.txt
python3 -c "open('b.bin','wb').write(bytes(range(256)) * 40)"
rbis build "$here/fixtures/modules.rbis" -o modules.elf --iso --module a.txt --module b.bin > /dev/null
for mode in bios uefi; do
  boot modules.iso "mod-$mode.log" "$mode"
  for line in "modules: 2" "module 0: /boot/a.txt, 22 bytes" "module 1: /boot/b.bin, 10240 bytes, sum 1305600" "the first one says: Hello from a module!"; do
    if ! grep -qF "$line" "mod-$mode.log"; then echo "boot test (modules, $mode): the serial port never said '$line'. It said:"; cat "mod-$mode.log"; exit 1; fi
  done
done
rbis build "$here/fixtures/modules.rbis" -o nomodules.elf --iso > /dev/null
boot nomodules.iso nomod.log
grep -qF "modules: 0" nomod.log || { echo "boot test (modules): a kernel booted without modules should count 0. It said:"; cat nomod.log; exit 1; }
echo "boot test: Limine loads modules for the kernel on BIOS and UEFI (two files, found by path, right sizes and contents); none gives 0."

# Secure Boot: a key of our own, an image signed with it
openssl req -newkey rsa:2048 -nodes -keyout db.key -new -x509 -sha256 -days 30 -subj "/CN=RBIScript test/" -out db.crt 2> /dev/null
rbis build "$root/examples/os/hello-kernel.rbis" -o signed.elf --sign db.key db.crt
xorriso -osirrox on -indev signed.iso -extract /EFI/BOOT/BOOTX64.EFI disc.efi -extract /boot/limine/limine-uefi-cd.bin uefi-cd.bin > /dev/null 2>&1
chmod u+w uefi-cd.bin
mcopy -i uefi-cd.bin ::/EFI/BOOT/BOOTX64.EFI image.efi
sbverify --cert db.crt disc.efi > /dev/null
sbverify --cert db.crt image.efi > /dev/null
echo "boot test: Limine's EFI loader is signed with our key, on the disc and in the EFI boot image."
boot signed.iso signed.log uefi
expect signed.log "UEFI, with the config and kernel pinned by hash"

# Change the kernel inside the signed image (a few bytes of its text): Limine must refuse it, because it no longer
# matches the hash pinned in the config.
python3 - signed.iso tampered.iso <<'PY'
import sys
data = bytearray(open(sys.argv[1], 'rb').read())
old, new = b"Hello from RBIScript!", b"Owned from RBIScript!"
at = data.find(old)
assert at > 0 and data.find(old, at + 1) < 0, "the kernel's text should be in the image exactly once"
data[at:at + len(old)] = new
open(sys.argv[2], 'wb').write(data)
PY
boot tampered.iso tampered.log uefi 45
if grep -q "Owned from" tampered.log; then echo "boot test: a changed kernel started even though its hash is wrong!"; cat tampered.log; exit 1; fi
if grep -q "Hello from" tampered.log; then echo "boot test: the tampered image ran a kernel anyway:"; cat tampered.log; exit 1; fi
echo "boot test: a kernel changed after signing was refused (its hash no longer matches)."

# The same for a module: signed image with a module, then change the module's bytes. Limine must refuse to boot.
rbis build "$here/fixtures/modules.rbis" -o signedmod.elf --sign db.key db.crt --module a.txt > /dev/null
boot signedmod.iso signedmod.log uefi
grep -qF "the first one says: Hello from a module!" signedmod.log || { echo "boot test: the signed image with a module didn't boot:"; cat signedmod.log; exit 1; }
python3 - signedmod.iso tamperedmod.iso <<'PY'
import sys
data = bytearray(open(sys.argv[1], 'rb').read())
old, new = b"Hello from a module!", b"Owned from a module!"
at = data.find(old)
assert at > 0 and data.find(old, at + 1) < 0, "the module's text should be in the image exactly once"
data[at:at + len(old)] = new
open(sys.argv[2], 'wb').write(data)
PY
boot tamperedmod.iso tamperedmod.log uefi 45
if grep -q "the first one says" tamperedmod.log; then echo "boot test: a kernel started with a module whose hash is wrong:"; cat tamperedmod.log; exit 1; fi
echo "boot test: a module changed after signing was refused too."
