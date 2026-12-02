# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Checks which build a gateway.jar is: a release jar must hold none of the demo build's code or
# files (the classes from ignition-module/gateway/src/demo/java, the files from src/demo/resources);
# a demo jar must hold them. The packaging scripts run it on every gateway.jar they package.
#
#   python -I check-jar-demo.py GATEWAY_JAR release|demo
import os
import sys
import zipfile

if len(sys.argv) != 3 or sys.argv[2] not in ("release", "demo"):
    print("usage: check-jar-demo.py GATEWAY_JAR release|demo")
    sys.exit(2)
jar, kind = sys.argv[1], sys.argv[2]
here = os.path.dirname(os.path.abspath(__file__))
demo_root = os.path.join(here, "..", "..", "ignition-module", "gateway", "src", "demo")


def demo_entries():
    """What the demo build adds to the jar: its classes (by source file name) and its resources."""
    classes, files = set(), set()
    java = os.path.join(demo_root, "java")
    for d, _, names in os.walk(java):
        for n in names:
            if n.endswith(".java"):
                rel = os.path.relpath(os.path.join(d, n), java).replace(os.sep, "/")
                classes.add(rel[:-5])
    res = os.path.join(demo_root, "resources")
    for d, _, names in os.walk(res):
        for n in names:
            files.add(os.path.relpath(os.path.join(d, n), res).replace(os.sep, "/"))
    return classes, files


classes, files = demo_entries()
with zipfile.ZipFile(jar) as z:
    names = z.namelist()
found = []
for n in names:
    if n.endswith(".class"):
        if n[:-6].split("$")[0] in classes:
            found.append(n)
    elif n in files or n.startswith("demo/"):
        found.append(n)

if kind == "release":
    if found:
        print("ERROR: the release jar holds the demo build's code or files (build it with mvn clean package, without -Pdemo):")
        for n in found[:20]:
            print("  " + n)
        sys.exit(1)
    print("gateway.jar is a release build: none of the demo's %d classes or %d files in it" % (len(classes), len(files)))
else:
    if not classes:
        print("ERROR: this tree has no demo build (no sources in %s)" % os.path.normpath(demo_root))
        sys.exit(1)
    missing = [c + ".class" for c in sorted(classes) if c + ".class" not in names] + [f for f in sorted(files) if f not in names]
    if missing:
        print("ERROR: the demo jar lacks the demo build's code or files (build it with mvn -Pdemo clean package):")
        for n in missing[:20]:
            print("  " + n)
        sys.exit(1)
    print("gateway.jar is a demo build: %d demo classes and %d files in it" % (len(classes), len(files)))
