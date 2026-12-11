#!/bin/bash
# Build (and optionally test) the Play tool on macOS/Linux. No Gradle/Maven: plain javac + jar.
#   tool/build.sh        -> dist/mc-handoff.jar
#   tool/build.sh test   -> build + run the test suite
set -euo pipefail
TOOL="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$TOOL/.." && pwd)"

if [ -n "${HANDOFF_JAVA_HOME:-}" ]; then JDK="$HANDOFF_JAVA_HOME"
elif [ -x /usr/libexec/java_home ]; then JDK="$(/usr/libexec/java_home -v 25+)"
else JDK="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
fi
echo "Using JDK: $JDK"

BUILD="$TOOL/build"
rm -rf "$BUILD"
mkdir -p "$BUILD/classes" "$BUILD/test-classes" "$ROOT/dist"

find "$TOOL/src" -name '*.java' > "$BUILD/sources.txt"
"$JDK/bin/javac" --release 25 -encoding UTF-8 -Xlint:unchecked,deprecation -d "$BUILD/classes" @"$BUILD/sources.txt"
printf 'Main-Class: handoff.app.Main\nEnable-Native-Access: ALL-UNNAMED\n' > "$BUILD/MANIFEST.MF"
"$JDK/bin/jar" --create --file "$ROOT/dist/mc-handoff.jar" --manifest "$BUILD/MANIFEST.MF" -C "$BUILD/classes" .
echo "Built dist/mc-handoff.jar"

if [ "${1:-build}" = "test" ]; then
  shift || true
  find "$TOOL/test" -name '*.java' > "$BUILD/test-sources.txt"
  "$JDK/bin/javac" --release 25 -encoding UTF-8 -cp "$BUILD/classes" -d "$BUILD/test-classes" @"$BUILD/test-sources.txt"
  "$JDK/bin/java" --enable-native-access=ALL-UNNAMED -Dhandoff.toolRoot="$ROOT" \
    -cp "$BUILD/classes:$BUILD/test-classes" handoff.test.TestRunner "$@"
fi
