#!/bin/sh
# eBPF kernel hooks for real: needs Linux, root (sudo) and bpftrace. CI installs bpftrace first.
set -e
jar="$(cd "$(dirname "${1:-target/rbis.jar}")" && pwd)/$(basename "${1:-target/rbis.jar}")"
here="$(cd "$(dirname "$0")" && pwd)"
out="$(sudo env "PATH=$PATH" java -jar "$jar" --no-color "$here/hooks.rbis.txt" 2>&1 | grep -v "^Picked up" | grep -v "^Attaching")"
echo "$out"
echo "$out" | grep -q "hook: cat opened /etc/hostname" && echo "$out" | grep -q "count: cat opened files" && ! echo "$out" | grep -q "timed out" \
    && echo "Kernel hooks worked." || { echo "Kernel hooks didn't behave as expected."; exit 1; }
