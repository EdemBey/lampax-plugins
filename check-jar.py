#!/usr/bin/env python3
"""A plugin must run on every LampaX: its classes.dex may call nothing newer than Android 6 (the app gives plugins no
desugar_jdk_libs), use nothing of the app but Plugin (and RatingPlugin, SkipPlugin, SyncPlugin, Releases, Debrid), and keep its classes in its own package. build.sh runs it.
Usage: check-jar.py <dexdump> <api-versions.xml> <classes.dex> <the plugin's class> <its API number>
"""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

MIN = 23
dexdump, versions, dex, main, api = sys.argv[1:]
# What came with an API number: a plugin that says less would be given to a LampaX without it
# (a plugin's own class stands before a method it inherits, so those of Plugin itself are told by their name and signature)
CAME = {2: r"(Rating|Skip)Plugin(\$Ask|\$Score)?;|Plugin\$(Audio|Kept|Problem|Check|Reply|Choice|Done|Answer|Socket|Heard|Anime|Own|WatchOrder|PartSeason|PartRow)|Plugin(\$Item)?;\.(http|mp4|lang|fetch|title|audio):"
           r"|Plugin;\.(appKey|badKey|yummy):|Plugin\$Title;\.(picked|choices|page|card|place|part|original|filmName|filmOriginals|watchOrder|order|own|showName|showOriginal|showImdb|showYear):|Plugin\$Stream;\.(skips|voices|key|source|anime):"
           r"|Plugin\$Stream;\.<init>:\(Ljava/lang/String;Ljava/util/Map;(Ljava/util/List;){2}Ljava"
           r"|Plugin\$Item;\.<init>:\((Ljava/lang/String;){3}Ljava/util/Map;Ljava|Plugin\$Option;\.<init>:\((Ljava/lang/String;){4}"
           r"|;\.(players|local):\(Ljava/lang/String;\)Ljava/lang/String;|;\.(serveAll|checkHosts|checked):|;\.quality:\(Ljava/util/Collection;\)Ljava/lang/String;"
           r"|;\.option:\((Ljava/lang/String;){2}\)V|lampanative/(Releases|Debrid)[;$]",
        3: r"SyncPlugin[;$]"}
package = main.rpartition(".")[0].replace(".", "/") + "/"
since, supers = {}, {}
for c in ET.parse(versions).getroot().iter("class"):
    cs = int(c.get("since", "1"))
    since[c.get("name")] = (cs, {m.get("name"): int(m.get("since", cs)) for m in c.iter("method")})
    supers[c.get("name")] = [e.get("name") for e in c if e.tag in ("extends", "implements")]


def method_since(c, m, seen=()):
    if c in since and m in since[c][1]:
        return since[c][1][m]
    for p in supers.get(c, []):
        if p not in seen:
            s = method_since(p, m, seen + (c,))
            if s is not None:
                return s
    return None


bad, cls, classes = set(), "", set()
for line in subprocess.run([dexdump, "-d", dex], capture_output=True, text=True, errors="replace", check=True).stdout.splitlines():
    m = re.search(r"Class descriptor\s+: 'L([^;]+);'", line)
    if m:
        cls = m.group(1)
        classes.add(cls)
        if not cls.startswith(package) and cls != "com/android/tools/r8/RecordTag":
            bad.add("{} isn't in the package of {}".format(cls, main))
        continue
    for c, name, sig in re.findall(r"L((?:java|javax|android|org/json|dalvik)/[^;]+);\.([^:]+):(\([^ ]*)", line):
        level = 99 if c not in since else max(since[c][0], method_since(c, name + sig) or 0)
        if level > MIN:
            bad.add("{} calls {}.{}: {}".format(cls, c, name, "unknown to Android" if level == 99 else "Android API " + str(level)))
    for n, new in CAME.items():
        if int(api) < n and re.search(new, line):
            bad.add("{} uses what came with API {}: say \"api\":{} in plugin.json".format(cls, n, n))
    for c in re.findall(r"L(local/lampanative/[^;]+);", line):
        if not re.match(r"local/lampanative/((Rating|Skip|Sync)?Plugin|Releases|Debrid)(\$|$)", c):
            bad.add("{} uses the app's {}, only Plugin, RatingPlugin, SkipPlugin, SyncPlugin, Releases and Debrid are for plugins".format(cls, c))
if main.replace(".", "/") not in classes:
    bad.add("there is no class {} in it: see \"class\" in plugin.json".format(main))
if bad:
    sys.exit("\n".join(sorted(bad)))
