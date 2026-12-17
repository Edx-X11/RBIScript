#!/bin/sh
# rbis fmt: lays out a messy file as expected, is idempotent, keeps CRLF, reports with --check and --diff, and
# leaves a file that doesn't read alone.
set -e
jar="$(cd "$(dirname "${1:-target/rbis.jar}")" && pwd)/$(basename "${1:-target/rbis.jar}")"
here="$(cd "$(dirname "$0")" && pwd)"
rbis() { java -jar "$jar" --no-color "$@" 2>&1 | grep -v "^Picked up"; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
cp "$here/fixtures/messy.rbis" "$tmp/messy.rbis"

if java -jar "$jar" fmt --check "$tmp/messy.rbis" > /dev/null 2>&1; then echo "--check should fail on a messy file"; exit 1; fi
rbis fmt --diff "$tmp/messy.rbis" | grep -q "^+            print(\"small\")" || { echo "--diff didn't show the change"; exit 1; }
cmp -s "$here/fixtures/messy.rbis" "$tmp/messy.rbis" || { echo "--check or --diff changed the file"; exit 1; }

rbis fmt "$tmp/messy.rbis" | grep -q "1 file, 1 changed" || { echo "rbis fmt didn't format it"; exit 1; }
diff -u "$here/fixtures/messy.expected.rbis" "$tmp/messy.rbis" || { echo "rbis fmt laid it out differently"; exit 1; }
java -jar "$jar" fmt --check "$tmp/messy.rbis" > /dev/null 2>&1 || { echo "a second run would change it again"; exit 1; }

# Windows line endings stay Windows line endings
sed 's/$/\r/' "$here/fixtures/messy.rbis" > "$tmp/crlf.rbis"
rbis fmt "$tmp/crlf.rbis" > /dev/null
sed 's/$/\r/' "$here/fixtures/messy.expected.rbis" > "$tmp/crlf.expected"
cmp -s "$tmp/crlf.expected" "$tmp/crlf.rbis" || { echo "CRLF wasn't kept"; exit 1; }

# a folder: every .rbis under it; a file that doesn't read is reported and left alone
mkdir -p "$tmp/proj/sub"
printf 'fn ok() {\nreturn 1\n}\n' > "$tmp/proj/sub/a.rbis"
printf 'let s = "never closed\n' > "$tmp/proj/broken.rbis"
cp "$tmp/proj/broken.rbis" "$tmp/broken.before"
if java -jar "$jar" --no-color fmt "$tmp/proj" > "$tmp/out.txt" 2>&1; then echo "a broken file should make rbis fmt fail"; exit 1; fi
grep -q "2 files, 1 changed, 1 couldn't be read" "$tmp/out.txt" || { cat "$tmp/out.txt"; echo "the folder summary is wrong"; exit 1; }
cmp -s "$tmp/broken.before" "$tmp/proj/broken.rbis" || { echo "rbis fmt changed a file it couldn't read"; exit 1; }
grep -q "^    return 1$" "$tmp/proj/sub/a.rbis" || { echo "the file in the sub-folder wasn't formatted"; exit 1; }

# the examples are kept formatted
(cd "$here/../.." && java -jar "$jar" fmt --check examples > "$tmp/examples.txt" 2>&1) || { cat "$tmp/examples.txt"; echo "examples/ isn't formatted: run rbis fmt examples"; exit 1; }
echo "rbis fmt works: layout, idempotence, CRLF, --check, --diff, folders and broken files."
