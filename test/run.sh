#!/bin/bash
# The plugins' tests on this computer's Java, after ./build.sh. LAMPAX: the app checkout (its tools/check.sh downloads org.json).
set -euo pipefail
cd "$(dirname "$0")/.."
LAMPAX="${LAMPAX:-../lampa-native-fork}"
CP="$(ls "$LAMPAX"/tools/lib/json-*.jar):build/api:build/classes/aksor:build/classes/collaps:build/classes/cdnvideohub:build/classes/fanserials:build/classes/alloha"
javac -encoding UTF-8 -Xlint:all -Werror -cp "$CP" -d build/test test/*.java
java -cp "$CP:build/test" lampax.aksor.AksorTest
java -ea -cp "$CP:build/test" lampax.collaps.CollapsTest
java -ea -cp "$CP:build/test" lampax.cdnvideohub.CdnVideoHubTest
java -ea -cp "$CP:build/test" lampax.fanserials.FanSerialsTest
java -ea -cp "$CP:build/test" lampax.alloha.AllohaTest
