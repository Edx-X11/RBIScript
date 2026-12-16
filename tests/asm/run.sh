#!/bin/sh
# asm! on Linux x86-64: assembled code really runs, and the registers rbis relies on survive it.
set -e
jar="${1:-target/rbis.jar}"
here="$(cd "$(dirname "$0")" && pwd)"
out="$(java --enable-native-access=ALL-UNNAMED -jar "$jar" --no-color "$here/run.rbis.txt" 2>&1 | grep -v "^Picked up")"
expected="5
40
5050 0
6 578437695752307201
12
true
9
1
4002000"
if [ "$out" = "$expected" ]; then echo "asm! ran: 9 checks."; else echo "asm! didn't behave as expected. Got:"; echo "$out"; exit 1; fi
