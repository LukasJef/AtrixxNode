#!/usr/bin/env python3
"""
Builds an AtrixxNode Java runtime bundle (tar.xz) from Termux's OpenJDK packages.

Termux builds OpenJDK against Android's bionic libc, so the binaries run natively on
any arm64 Android phone. We download openjdk-N plus its shared-library dependencies,
and repack them into:

    jvm/   -> JAVA_HOME (bin/java, lib/server/libjvm.so, ...)
    lib/   -> dependency .so files (put on LD_LIBRARY_PATH by the app)

Usage: build_jre_bundle.py <major> <out_dir>
"""
import hashlib
import io
import lzma
import os
import shutil
import sys
import tarfile
import urllib.request

REPO = "https://packages.termux.dev/apt/termux-main"
ARCH = "aarch64"
PREFIX = "data/data/com.termux/files/usr"
# Packages we never need for a headless server (audio pulls in a large tree).
SKIP = {"alsa-plugins", "alsa-lib", "pulseaudio", "ca-certificates-java", "ca-certificates", "termux-tools"}
EXTRA = ["libc++"]


def fetch(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "AtrixxNode-runtime-builder"})
    with urllib.request.urlopen(req, timeout=120) as r:
        return r.read()


def parse_packages(text: str) -> dict:
    pkgs = {}
    for block in text.split("\n\n"):
        fields = {}
        for line in block.splitlines():
            if ": " in line and not line.startswith(" "):
                k, v = line.split(": ", 1)
                fields[k] = v
        if "Package" in fields:
            pkgs[fields["Package"]] = fields
    return pkgs


def deps_of(p: dict) -> list:
    out = []
    for d in p.get("Depends", "").split(","):
        name = d.strip().split(" ")[0].split("|")[0].strip()
        if name:
            out.append(name)
    return out


def resolve(pkgs: dict, roots: list) -> list:
    seen, order, stack = set(), [], list(roots)
    while stack:
        n = stack.pop()
        if n in seen or n in SKIP:
            continue
        if n not in pkgs:
            print(f"  ! dependency {n} not in index, skipping")
            continue
        seen.add(n)
        order.append(n)
        stack.extend(deps_of(pkgs[n]))
    return order


def deb_data_tar(deb: bytes) -> tarfile.TarFile:
    assert deb[:8] == b"!<arch>\n", "not an ar archive"
    pos = 8
    while pos < len(deb):
        header = deb[pos:pos + 60]
        name = header[:16].decode().strip().rstrip("/")
        size = int(header[48:58].decode().strip())
        data = deb[pos + 60:pos + 60 + size]
        pos += 60 + size + (size & 1)
        if name.startswith("data.tar"):
            if name.endswith(".xz"):
                return tarfile.open(fileobj=io.BytesIO(lzma.decompress(data)))
            return tarfile.open(fileobj=io.BytesIO(data))
    raise RuntimeError("deb has no data.tar")


def main():
    major, out_dir = sys.argv[1], sys.argv[2]
    os.makedirs(out_dir, exist_ok=True)
    print("Fetching Termux package index…")
    pkgs = parse_packages(fetch(f"{REPO}/dists/stable/main/binary-{ARCH}/Packages").decode())
    root = f"openjdk-{major}"
    if root not in pkgs:
        sys.exit(f"{root} not found in Termux repo")
    names = resolve(pkgs, [root] + EXTRA)
    print("Packages:", ", ".join(f"{n} {pkgs[n]['Version']}" for n in names))

    stage = os.path.join(out_dir, f"stage-{major}")
    shutil.rmtree(stage, ignore_errors=True)
    for n in names:
        deb = fetch(f"{REPO}/{pkgs[n]['Filename']}")
        expected = pkgs[n].get("SHA256")
        if expected and hashlib.sha256(deb).hexdigest() != expected:
            sys.exit(f"checksum mismatch for {n}")
        with deb_data_tar(deb) as t:
            t.extractall(stage, filter="tar")

    usr = os.path.join(stage, PREFIX)
    jvms = os.path.join(usr, "lib", "jvm")
    jdk = next(d for d in os.listdir(jvms) if d.startswith("java-"))
    bundle = os.path.join(out_dir, f"bundle-{major}")
    shutil.rmtree(bundle, ignore_errors=True)
    # symlinks=False dereferences links (Termux uses absolute /data/data/com.termux links).
    shutil.copytree(os.path.join(jvms, jdk), os.path.join(bundle, "jvm"), symlinks=False, ignore_dangling_symlinks=True,
                    ignore=shutil.ignore_patterns("demo", "man", "src.zip", "*.diz", "jmods"))
    libdir = os.path.join(bundle, "lib")
    os.makedirs(libdir)
    for f in os.listdir(os.path.join(usr, "lib")):
        src = os.path.join(usr, "lib", f)
        if ".so" in f and os.path.exists(src) and not os.path.isdir(src):
            shutil.copy2(src, os.path.join(libdir, f), follow_symlinks=True)

    # Termux links lib/security/cacerts to a file from ca-certificates-java under its own prefix, so the
    # link is dangling here. Without cacerts Java can't make HTTPS connections (Paper/Forge downloads),
    # so copy a real cacerts keystore from a JDK on the build machine, and refuse to build without one.
    cacerts = os.path.join(bundle, "jvm", "lib", "security", "cacerts")
    if not os.path.isfile(cacerts) or os.path.getsize(cacerts) < 10_000:
        import glob
        candidates = [os.path.join(os.environ.get("JAVA_HOME", ""), "lib", "security", "cacerts"),
                      "/etc/ssl/certs/java/cacerts"] + sorted(glob.glob("/usr/lib/jvm/*/lib/security/cacerts"))
        src = next((c for c in candidates if os.path.isfile(c) and os.path.getsize(c) > 10_000), None)
        if src is None:
            sys.exit("No cacerts keystore found on the build machine (set JAVA_HOME to a JDK)")
        os.makedirs(os.path.dirname(cacerts), exist_ok=True)
        if os.path.lexists(cacerts):
            os.remove(cacerts)
        shutil.copy(src, cacerts)
        print(f"cacerts from {src} ({os.path.getsize(cacerts)} bytes)")

    out = os.path.join(out_dir, f"java-{major}-android-arm64.tar.xz")
    with tarfile.open(out, "w:xz", preset=9) as t:
        for name in ("jvm", "lib"):
            t.add(os.path.join(bundle, name), arcname=name)
    digest = hashlib.sha256(open(out, "rb").read()).hexdigest()
    size = os.path.getsize(out)
    with open(os.path.join(out_dir, f"java-{major}.sha256"), "w") as f:
        f.write(f"{digest} {size}\n")
    print(f"Built {out} ({size / 1e6:.1f} MB) sha256={digest}")
    shutil.rmtree(stage)
    shutil.rmtree(bundle)


if __name__ == "__main__":
    main()
