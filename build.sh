#!/bin/bash
# Builds plugins/<id>-<version>.jar for each src/*/plugin.json and the signed plugins.json.
# LAMPAX: the app checkout whose Plugin API the plugins compile against (default ../lampa-native-fork).
# PLUGIN_KEY: the EC P-256 signing key (default ~/.config/lampax-plugins/key.pem; made when missing).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"
LAMPAX="${LAMPAX:-$ROOT/../lampa-native-fork}"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/36.1.0"
ANDROID_JAR="$SDK/platforms/android-36/android.jar"
KEY="${PLUGIN_KEY:-$HOME/.config/lampax-plugins/key.pem}"
PLUGIN_JAVA="$LAMPAX/app/src/local/lampanative/Plugin.java"

[ -f "$PLUGIN_JAVA" ] || { echo "Plugin.java is missing: set LAMPAX to the app checkout" >&2; exit 1; }
[ -f "$ANDROID_JAR" ] || { echo "android.jar is missing: $ANDROID_JAR" >&2; exit 1; }

if [ ! -f "$KEY" ]; then
    mkdir -p "$(dirname "$KEY")"
    (umask 077; openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out "$KEY" >/dev/null)
    chmod 600 "$KEY"
fi

rm -rf build
mkdir -p build/api build/classes build/dex plugins

# The plugin API and what Plugin.java references, compiled once; not part of any plugin jar.
javac -encoding UTF-8 --release 21 -cp "$ANDROID_JAR" -sourcepath "$LAMPAX/app/src" -implicit:class -d build/api "$PLUGIN_JAVA"

shopt -s nullglob
metas=(src/*/plugin.json)
[ "${#metas[@]}" -gt 0 ] || { echo "no src/*/plugin.json found" >&2; exit 1; }
for meta in "${metas[@]}"; do
    dir="$(dirname "$meta")"
    id="$(python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1], encoding="utf-8"))["id"])' "$meta")"
    version="$(python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1], encoding="utf-8"))["version"])' "$meta")"
    classes="build/classes/$id"
    dex="build/dex/$id"
    mkdir -p "$classes" "$dex"
    find "$dir" -name '*.java' -exec javac -encoding UTF-8 --release 21 -Xlint:all -Werror \
        -cp "build/api:$ANDROID_JAR" -d "$classes" {} +
    find "$classes" -name '*.class' -exec "$BT/d8" --release --min-api 23 \
        --lib "$ANDROID_JAR" --classpath "build/api" --output "$dex" {} +
    [ -f "$dex/classes.dex" ] && [ ! -f "$dex/classes2.dex" ] || { echo "d8 did not write one classes.dex for $id" >&2; exit 1; }
    jar="$ROOT/plugins/$id-$version.jar"
    rm -f "$jar"
    touch -t 202612261450.00 "$dex/classes.dex" # the same code gives the same jar: an unchanged plugin keeps its sha256
    (cd "$dex" && zip -qX "$jar" classes.dex)
done

# The index text is signed as-is and stored verbatim in "index".
python3 -I - "$ROOT" "$PLUGIN_JAVA" "$KEY" <<'PY'
import base64
import glob
import hashlib
import json
import os
import re
import subprocess
import sys

root, plugin_java, key = sys.argv[1:4]
with open(os.path.join(root, "repo.json"), encoding="utf-8") as f:
    repo = json.load(f)
with open(plugin_java, encoding="utf-8") as f:
    m = re.search(r"public\s+static\s+final\s+int\s+API\s*=\s*(\d+)\s*;", f.read())
if not m:
    raise SystemExit("API constant not found in Plugin.java")
api = int(m.group(1))

plugins = []
for meta_path in sorted(glob.glob(os.path.join(root, "src", "*", "plugin.json"))):
    with open(meta_path, encoding="utf-8") as f:
        meta = json.load(f)
    rel = "plugins/{}-{}.jar".format(meta["id"], meta["version"])
    with open(os.path.join(root, rel), "rb") as f:
        data = f.read()
    plugins.append({
        "id": meta["id"],
        "name": meta["name"],
        "version": meta["version"],
        "api": api,
        "class": meta["class"],
        "file": rel,
        "size": len(data),
        "sha256": hashlib.sha256(data).hexdigest(),
    })

index = json.dumps({"name": repo["name"], "plugins": plugins}, ensure_ascii=False, separators=(",", ":"))
sig = subprocess.run(["openssl", "dgst", "-sha256", "-sign", key],
                     input=index.encode("utf-8"), stdout=subprocess.PIPE, check=True).stdout
pub = subprocess.run(["openssl", "pkey", "-in", key, "-pubout", "-outform", "DER"],
                     stdout=subprocess.PIPE, check=True).stdout
envelope = {
    "key": base64.b64encode(pub).decode("ascii"),
    "signature": base64.b64encode(sig).decode("ascii"),
    "index": index,
}
with open(os.path.join(root, "plugins.json"), "w", encoding="utf-8") as f:
    json.dump(envelope, f, ensure_ascii=False, indent=2)
    f.write("\n")
PY
