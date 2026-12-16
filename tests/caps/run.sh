#!/bin/sh
# The command-line sandbox: rbis --allow-read=<this folder> --allow-run=echo, checked line by line.
set -e
jar="${1:-target/rbis.jar}"
here="$(cd "$(dirname "$0")" && pwd)"
out="$(java -jar "$jar" --no-color --allow-read="$here" --allow-run=echo "$here/sandboxed.rbis.txt" "$here" 2>&1 | grep -v '^Picked up')"
expected="read this folder -> true
read elsewhere -> no
write -> no
echo -> hi
other program -> no
env -> no
web -> no
with caps can't widen -> no
an event handler -> no"
if [ "$out" = "$expected" ]; then
    echo "The sandbox held: 9 checks."
else
    echo "The sandbox didn't behave as expected. Got:"
    echo "$out"
    exit 1
fi
