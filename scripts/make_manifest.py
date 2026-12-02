#!/usr/bin/env python3
"""Writes runtimes.json for the `runtimes` GitHub release. Usage: make_manifest.py <dist_dir> <owner/repo>"""
import json
import os
import sys

dist, repo = sys.argv[1], sys.argv[2]
base = f"https://github.com/{repo}/releases/download/runtimes"
manifest = {"java": [], "playit": None}

for f in sorted(os.listdir(dist)):
    if f.startswith("java-") and f.endswith(".sha256"):
        major = int(f[len("java-"):-len(".sha256")])
        sha, size = open(os.path.join(dist, f)).read().split()
        manifest["java"].append({"major": major, "url": f"{base}/java-{major}-android-arm64.tar.xz", "sha256": sha, "size": int(size)})
    if f == "playitd.sha256":
        sha, size = open(os.path.join(dist, f)).read().split()
        manifest["playit"] = {"url": f"{base}/playitd-android-arm64", "sha256": sha, "size": int(size)}

with open(os.path.join(dist, "runtimes.json"), "w") as out:
    json.dump(manifest, out, indent=2)
print(json.dumps(manifest, indent=2))
