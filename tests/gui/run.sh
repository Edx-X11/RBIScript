#!/bin/sh
# Opens a view in a real window on a virtual screen, clicks its button twice and its toggle once with
# java.awt.Robot, and checks the script saw the clicks. Run it under a display: xvfb-run -a sh tests/gui/run.sh JAR
set -eu
jar="$1"
here=$(dirname "$0")
tmp=$(mktemp -d)
javac -d "$tmp" "$here/Robot.java"
java -jar "$jar" --no-color "$here/fixtures/window.rbis" "$tmp/robot-done" > "$tmp/out.txt" 2>&1 &
app=$!
sleep 4
# with no window manager the window sits at the top left: "Add one" is at (68, 112), the toggle at (318, 74)
java -cp "$tmp" Robot 68 112 2
java -cp "$tmp" Robot 318 74 1
touch "$tmp/robot-done"   # the script waits for this, so a slow machine can't make it close too early
wait "$app"
cat "$tmp/out.txt"
grep -q "clicks after the robot: 2 night: false" "$tmp/out.txt"
echo "The window worked: two clicks counted and the toggle switched off."
