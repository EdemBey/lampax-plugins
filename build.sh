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
RATING_JAVA="$LAMPAX/app/src/local/lampanative/RatingPlugin.java"
SKIP_JAVA="$LAMPAX/app/src/local/lampanative/SkipPlugin.java"
SYNC_JAVA="$LAMPAX/app/src/local/lampanative/SyncPlugin.java"
RELEASES_JAVA="$LAMPAX/app/src/local/lampanative/Releases.java"
DEBRID_JAVA="$LAMPAX/app/src/local/lampanative/Debrid.java"

[ -f "$PLUGIN_JAVA" ] || { echo "Plugin.java is missing: set LAMPAX to the app checkout" >&2; exit 1; }
[ -f "$ANDROID_JAR" ] || { echo "android.jar is missing: $ANDROID_JAR" >&2; exit 1; }

# The apps pin the key: an index signed with another is refused by every one that has this repository.
if [ -f plugins.json ]; then
    old="$(python3 -I -c 'import json; print(json.load(open("plugins.json", encoding="utf-8"))["key"])')"
    if [ ! -f "$KEY" ] || [ "$(openssl pkey -in "$KEY" -pubout -outform DER | base64 | tr -d '\n')" != "$old" ]; then
        echo "plugins.json is signed with another key than $KEY." >&2
        echo "Your own copy of this repository: rm -r plugins plugins.json, and build again. Otherwise put the right key there." >&2
        exit 1
    fi
elif [ -n "$(ls plugins/*.jar 2>/dev/null)" ]; then
    echo "plugins/ has jars but there is no plugins.json: bring it back (git checkout plugins.json)" >&2
    exit 1
fi

if [ ! -f "$KEY" ]; then
    mkdir -p "$(dirname "$KEY")"
    (umask 077; openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out "$KEY" >/dev/null)
    chmod 600 "$KEY"
fi

rm -rf build
mkdir -p build/api build/classes build/dex plugins

# The plugin API (Plugin, RatingPlugin, and the torrents' Releases and Debrid, SkipPlugin, SyncPlugin) and what they reference, compiled
# once; not part of any plugin jar. The last four are for a LampaX that has them (1.9; SyncPlugin: API 3).
api=("$PLUGIN_JAVA" "$RATING_JAVA")
for more in "$SKIP_JAVA" "$SYNC_JAVA" "$RELEASES_JAVA" "$DEBRID_JAVA"; do
    if [ -f "$more" ]; then api+=("$more"); fi
done
javac -encoding UTF-8 --release 21 -cp "$ANDROID_JAR" -sourcepath "$LAMPAX/app/src" -implicit:class -d build/api "${api[@]}"

shopt -s nullglob
metas=(src/*/plugin.json)
[ "${#metas[@]}" -gt 0 ] || { echo "no src/*/plugin.json found" >&2; exit 1; }
for meta in "${metas[@]}"; do
    dir="$(dirname "$meta")"
    if python3 -I -c 'import json,sys; sys.exit(0 if "data" in json.load(open(sys.argv[1], encoding="utf-8")) else 1)' "$meta"; then continue; fi # data: nothing to build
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
    main="$(python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1], encoding="utf-8"))["class"])' "$meta")"
    api="$(python3 -I -c 'import json,sys; print(int(json.load(open(sys.argv[1], encoding="utf-8")).get("api", 1)))' "$meta")"
    python3 -I check-jar.py "$BT/dexdump" "$SDK/platforms/android-36/data/api-versions.xml" "$dex/classes.dex" "$main" "$api" || { echo "$id: not built, see above" >&2; exit 1; }
    jar="$ROOT/build/$id-$version.jar"
    chmod 644 "$dex/classes.dex" # zip keeps the mode, which the umask sets
    touch -t 202612261450.00 "$dex/classes.dex" # the same code gives the same jar: an unchanged plugin keeps its sha256
    (cd "$dex" && zip -qX "$jar" classes.dex)
done

# The index text is signed as-is and stored verbatim in "index". "plugins": the newest API 1 version of each source, all LampaX 1.8 reads
# and can run: an interface plugin (kind "interface") is never in it, whatever its api, or 1.8 would list it as a source. "versions": the
# last KEEP of each, of any kind, for any app since; their jars stay in plugins/. A plugin that is data (plugin.json has "data") has
# no jar, class, size or sha256: its data is in the signed index.
python3 -I - "$ROOT" "$KEY" <<'PY'
import base64
import hashlib
import glob
import json
import os
import shutil
import subprocess
import sys

KEEP = 5
root, key = sys.argv[1:3]


def path(*names):
    return os.path.join(root, *names)


def read(name):
    with open(name, encoding="utf-8") as f:
        return json.load(f)


repo = read(path("repo.json"))
before = json.loads(read(path("plugins.json"))["index"]) if os.path.exists(path("plugins.json")) else {"plugins": []}
versions = before.get("versions", before["plugins"])
versions = versions + [v for v in before["plugins"] if v not in versions]
ids, examples = [], []
for meta_path in sorted(glob.glob(path("src", "*", "plugin.json"))):
    meta = read(meta_path)
    if meta["id"] in ids:
        raise SystemExit("{}: two plugins with this id".format(meta["id"]))
    ids.append(meta["id"])
    if meta.get("example"):
        examples.append(meta["id"])
    old = [v for v in versions if v["id"] == meta["id"]]
    same = [v for v in old if v["version"] == meta["version"]]
    entry = {
        "id": meta["id"],
        "name": meta["name"],
        "version": meta["version"],
        "api": meta.get("api", 1),
    }
    if "data" in meta:
        if meta.get("kind") != "interface" or not meta.get("part"):
            raise SystemExit("{}: data is for an interface plugin with a part".format(meta["id"]))
        if any(k in meta for k in ("class", "file", "size", "sha256")):
            raise SystemExit("{}: a plugin that is data has no class, file, size or sha256".format(meta["id"]))
        entry["data"] = meta["data"]
        if same and same[0].get("data") != meta["data"]:
            raise SystemExit("{}: the data changed, raise its version".format(meta["id"]))
    else:
        rel = "plugins/{}-{}.jar".format(meta["id"], meta["version"])
        with open(path("build", os.path.basename(rel)), "rb") as f:
            data = f.read()
        sha = hashlib.sha256(data).hexdigest()
        if same and same[0]["sha256"] != sha:
            raise SystemExit("{}: the code changed, raise its version".format(meta["id"]))
        entry.update({"class": meta["class"], "file": rel, "size": len(data), "sha256": sha})
        shutil.copyfile(path("build", os.path.basename(rel)), path(rel))
    if same and same[0]["api"] != meta.get("api", 1):
        raise SystemExit("{}: its api changed, raise its version".format(meta["id"]))
    if any(v["version"] > meta["version"] for v in old):
        raise SystemExit("{}: a newer version was built already".format(meta["id"]))
    for extra in ("kind", "part", "date", "about"):
        if meta.get(extra):
            entry[extra] = meta[extra]
    versions = [v for v in versions if v not in same] + [entry]

gone = {v["id"] for v in versions} - set(ids)
if gone - set(os.environ.get("DROP", "").split()):
    raise SystemExit("no src for {}: to take a plugin out of the repository run DROP=\"{}\" ./build.sh".format(*[" ".join(sorted(gone))] * 2))
versions = [v for v in versions if v["id"] in ids]
versions.sort(key=lambda v: (v["id"], -v["version"]))



def newer(v, same_api):
    return sum(w["id"] == v["id"] and w["version"] > v["version"] and (not same_api or w["api"] == v["api"]) for w in versions)


# The newest of each API number stays however old: an older LampaX has nothing else to run.
versions = [v for v in versions if newer(v, False) < KEEP or newer(v, True) == 0]
plugins = []
for v in versions:
    if v["api"] == 1 and v.get("kind", "source") == "source" and "data" not in v and all(p["id"] != v["id"] for p in plugins):
        plugins.append(v)
for jar in glob.glob(path("plugins", "*.jar")):
    if "plugins/" + os.path.basename(jar) not in [v["file"] for v in versions if "file" in v]:
        os.remove(jar)

for v in versions:
    if "file" in v:
        if not os.path.exists(path(v["file"])):
            raise SystemExit("{} is missing: bring it back (git checkout plugins)".format(v["file"]))
        with open(path(v["file"]), "rb") as f:
            if hashlib.sha256(f.read()).hexdigest() != v["sha256"]:
                raise SystemExit("{} isn't what was signed: bring it back (git checkout plugins)".format(v["file"]))

# An example stays for LampaX 1.8, where it is installed from here; newer ones have its source built in and aren't offered it.
index = json.dumps({"name": repo["name"], "plugins": plugins, "versions": [v for v in versions if v["id"] not in examples]}, ensure_ascii=False, separators=(",", ":"))
sig = subprocess.run(["openssl", "dgst", "-sha256", "-sign", key],
                     input=index.encode("utf-8"), stdout=subprocess.PIPE, check=True).stdout
pub = subprocess.run(["openssl", "pkey", "-in", key, "-pubout", "-outform", "DER"],
                     stdout=subprocess.PIPE, check=True).stdout
envelope = {
    "key": base64.b64encode(pub).decode("ascii"),
    "signature": base64.b64encode(sig).decode("ascii"),
    "index": index,
}
with open(path("plugins.json"), "w", encoding="utf-8") as f:
    json.dump(envelope, f, ensure_ascii=False, indent=2)
    f.write("\n")
PY
