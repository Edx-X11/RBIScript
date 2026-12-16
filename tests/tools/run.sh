#!/bin/sh
# rbis new (every template), explain and doctor, in a temporary folder.
set -e
jar="$(cd "$(dirname "${1:-target/rbis.jar}")" && pwd)/$(basename "${1:-target/rbis.jar}")"
rbis() { java -jar "$jar" --no-color "$@" 2>&1 | grep -v "^Picked up"; }
tmp="$(mktemp -d)"
cd "$tmp"
for t in tool service app setup; do
  rbis new "demo-$t" -t "$t" > /dev/null
  [ -f "demo-$t/main.rbis" ] || { echo "rbis new -t $t made nothing"; exit 1; }
done
(cd demo-tool && rbis test | tail -1 | grep -q "✓ 4 passed") || { echo "the tool template's tests failed"; exit 1; }
(cd demo-service && rbis test | tail -1 | grep -q "✓") || { echo "the service template's tests failed"; exit 1; }
(cd demo-app && rbis test | tail -1 | grep -q "✓") || { echo "the app template's tests failed"; exit 1; }
(cd demo-tool && rbis main.rbis Rbi --shout | grep -q "HELLO, RBI!") || { echo "the tool template didn't run"; exit 1; }
rbis explain ShellError | grep -q "what to do" || { echo "rbis explain failed"; exit 1; }
rbis explain fs | grep -q "a module" || { echo "rbis explain fs failed"; exit 1; }
rbis doctor | grep -q "Java" || { echo "rbis doctor failed"; exit 1; }
if java -jar "$jar" new demo-tool > /dev/null 2>&1; then echo "rbis new should refuse a folder that exists"; exit 1; fi
rm -rf "$tmp"
echo "rbis new, explain and doctor work."
