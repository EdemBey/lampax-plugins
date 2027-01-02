#!/bin/bash
# The plugins' tests on this computer's Java, after ./build.sh: every test/*Test.java. LAMPAX: the app checkout (its
# tools/check.sh downloads org.json).
set -euo pipefail
cd "$(dirname "$0")/.."
LAMPAX="${LAMPAX:-../lampa-native-fork}"
JSON="$(ls "$LAMPAX"/tools/lib/json-*.jar)"
# The app's own merge, its guard and the inputs its tests make, for SyncTest (they import nothing of Android; its jar is there for the names).
rm -rf build/app && mkdir -p build/app
javac -encoding UTF-8 -cp "$JSON:${ANDROID_HOME:-$HOME/Library/Android/sdk}/platforms/android-36/android.jar" -sourcepath "$LAMPAX/app/src:$LAMPAX/app/test" -implicit:class -d build/app \
    "$LAMPAX"/app/src/local/lampanative/{DriveRows,SyncGuard}.java "$LAMPAX"/app/test/local/lampanative/SyncFixtures.java
CP="$JSON:build/api:build/app$(printf ':%s' build/classes/*)"
rm -rf build/test && mkdir -p build/test
javac -encoding UTF-8 -Xlint:all -Werror -cp "$CP" -d build/test test/*.java
for t in test/*Test.java; do
    java -ea -cp "$CP:build/test" "$(sed -n 's/^package \(.*\);/\1/p' "$t").$(basename "$t" .java)"
done
