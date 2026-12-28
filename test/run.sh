#!/bin/bash
# The plugins' tests on this computer's Java, after ./build.sh: every test/*Test.java. LAMPAX: the app checkout (its
# tools/check.sh downloads org.json).
set -euo pipefail
cd "$(dirname "$0")/.."
LAMPAX="${LAMPAX:-../lampa-native-fork}"
CP="$(ls "$LAMPAX"/tools/lib/json-*.jar):build/api$(printf ':%s' build/classes/*)"
rm -rf build/test && mkdir -p build/test
javac -encoding UTF-8 -Xlint:all -Werror -cp "$CP" -d build/test test/*.java
for t in test/*Test.java; do
    java -ea -cp "$CP:build/test" "$(sed -n 's/^package \(.*\);/\1/p' "$t").$(basename "$t" .java)"
done
