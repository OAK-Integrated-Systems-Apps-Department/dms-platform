#!/usr/bin/env python3
"""Writes gateway-manifest.json and SHA256SUMS for a folder of gateway release files.

    release-manifest.py <folder> <version>

Only native installers are recognised, by name:
    DMS-Gateway-<version>-windows.msi
    DMS-Gateway-<version>-linux-x64.deb            (Ubuntu / Debian)
    DMS-Gateway-<version>-linux-x64.rpm            (Rocky / RHEL / Fedora)
    DMS-Gateway-<version>-macos-<x64|arm64>.pkg
Anything else in the folder (a zip, tar.gz, jar, script...) is ignored, never listed. The manifest is what the DMS reads
(see GatewayArtifactService): it only offers a file whose real SHA-256 equals the one written here, and it applies the same
kind / system / CPU rules as below.
"""
import datetime, hashlib, json, os, re, sys

# kind -> (system, CPUs it may be built for)
NATIVE = {
    "msi": ("windows", {"x64"}),
    "deb": ("linux", {"x64"}),
    "rpm": ("linux", {"x64"}),
    "pkg": ("macos", {"x64", "arm64"}),
}
NAME = re.compile(r"^DMS-Gateway-(?P<v>[0-9A-Za-z][0-9A-Za-z._-]*?)-(?P<os>windows|linux|macos)(?:-(?P<arch>x64|arm64))?\.(?P<kind>msi|deb|rpm|pkg)$")


def classify(name, version):
    """(os, arch, kind) for a native installer of this version, else None."""
    m = NAME.match(name)
    if not m or m.group("v") != version:
        return None
    system, arches = NATIVE[m.group("kind")]
    arch = m.group("arch") or "x64"
    if m.group("os") != system or arch not in arches:
        return None
    return system, arch, m.group("kind")


def main(folder, version):
    files = []
    for name in sorted(os.listdir(folder)):
        c = classify(name, version)
        if not c:
            continue
        path = os.path.join(folder, name)
        h = hashlib.sha256()
        with open(path, "rb") as f:
            for chunk in iter(lambda: f.read(1 << 20), b""):
                h.update(chunk)
        files.append({"file": name, "os": c[0], "arch": c[1], "kind": c[2], "sha256": h.hexdigest(),
                      "size": os.path.getsize(path)})
    if not files:
        sys.exit("no native gateway installers for version %s in %s" % (version, folder))
    manifest = {"version": version, "releasedAt": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
                "files": files}
    with open(os.path.join(folder, "gateway-manifest.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2)
    with open(os.path.join(folder, "SHA256SUMS"), "w", encoding="ascii") as f:
        for e in files:
            f.write("%s  %s\n" % (e["sha256"], e["file"]))
    print("wrote manifest for %d installer(s): %s" % (len(files), ", ".join(e["file"] for e in files)))


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
