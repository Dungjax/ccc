#!/usr/bin/env python3
"""Build toolchain-aarch64.zip (clang + lld + libc++ + bionic sysroot) from Termux packages.

The Termux packages are built for Android/bionic aarch64, so the resulting
binaries run inside an Android app. Output layout inside the zip:

    usr/bin/clang, usr/bin/ld.lld, ...
    usr/lib/*.so, usr/lib/clang/<ver>/..., crt*.o, libc.so stubs ...
    usr/include/...  (bionic headers + libc++ under usr/include/c++/v1)

The IDE passes --sysroot=<toolchain dir> so <sysroot>/usr/... resolves, and sets
LD_LIBRARY_PATH=<toolchain>/usr/lib so the relocated binaries find their libs.

Run on an x86-64 Linux host with `dpkg-deb` available.
"""
import gzip
import os
import re
import shutil
import subprocess
import sys
import urllib.request
import zipfile

REPO = "https://packages.termux.dev/apt/termux-main"
ARCH = "aarch64"
PREFIX = "/data/data/com.termux/files/usr"
ROOTS = ["clang", "lld", "libc++", "ndk-sysroot", "libcompiler-rt"]
# Packages that are Termux plumbing, not needed by the compiler.
SKIP = {
    "termux-tools", "termux-exec", "termux-core", "termux-keyring", "termux-licenses",
    "termux-am", "termux-am-socket", "bash", "dash", "busybox", "dpkg", "apt", "coreutils",
    "python", "python-pip", "perl", "gawk", "sed", "grep", "findutils", "util-linux",
    "ncurses", "readline", "libandroid-support",
}
DROP_DIRS = ["share/man", "share/doc", "share/info", "share/locale", "share/bash-completion",
             "share/zsh", "share/vim", "share/emacs", "share/licenses", "var", "etc", "tmp"]

WORK = "toolchain-work"
OUT = "toolchain-aarch64.zip"


def fetch(url, dest=None):
    print("GET", url, flush=True)
    req = urllib.request.Request(url, headers={"User-Agent": "ccc-toolchain-builder"})
    with urllib.request.urlopen(req, timeout=300) as r:
        data = r.read()
    if dest:
        with open(dest, "wb") as f:
            f.write(data)
    return data


def load_index():
    base = f"{REPO}/dists/stable/main/binary-{ARCH}/Packages"
    try:
        text = gzip.decompress(fetch(base + ".gz")).decode("utf-8", "replace")
    except Exception as e:  # noqa: BLE001
        print("Packages.gz failed:", e, "- trying plain Packages")
        text = fetch(base).decode("utf-8", "replace")
    pkgs = {}
    for block in text.split("\n\n"):
        fields = {}
        key = None
        for line in block.splitlines():
            if line.startswith((" ", "\t")) and key:
                fields[key] += "\n" + line
            elif ":" in line:
                key, _, val = line.partition(":")
                fields[key] = val.strip()
        if "Package" in fields and "Filename" in fields:
            pkgs[fields["Package"]] = fields
    return pkgs


def deps_of(fields):
    raw = fields.get("Depends", "")
    out = []
    for part in raw.split(","):
        part = part.strip()
        if not part:
            continue
        first = part.split("|")[0].strip()
        name = re.sub(r"\s*\(.*\)", "", first).strip()
        if name:
            out.append(name)
    return out


def resolve(pkgs):
    seen, order, stack = set(), [], list(ROOTS)
    while stack:
        name = stack.pop()
        if name in seen or name in SKIP:
            continue
        if name not in pkgs:
            print("WARNING: package not in index:", name)
            continue
        seen.add(name)
        order.append(name)
        stack.extend(deps_of(pkgs[name]))
    return order


def resolve_link(path, stage):
    """Resolve a symlink inside the extracted tree (absolute targets are Termux paths)."""
    target = os.readlink(path)
    if target.startswith(PREFIX):
        return os.path.join(stage, PREFIX.lstrip("/"), os.path.relpath(target, PREFIX))
    if os.path.isabs(target):
        return os.path.join(stage, target.lstrip("/"))
    return os.path.normpath(os.path.join(os.path.dirname(path), target))


def real(p, stage):
    for _ in range(16):
        if not os.path.islink(p):
            return p
        p = resolve_link(p, stage)
    return p


def dereference(stage):
    """Replace every symlink by a real copy so the zip needs no symlink support."""
    base = os.path.join(stage, PREFIX.lstrip("/"))
    for _ in range(3):  # copied directories may contain further links
        links = []
        for dirpath, dirnames, filenames in os.walk(base, followlinks=False):
            for name in list(dirnames) + filenames:
                p = os.path.join(dirpath, name)
                if os.path.islink(p):
                    links.append(p)
        if not links:
            break
        for p in links:
            if not os.path.islink(p):
                continue
            tgt = real(p, stage)
            os.unlink(p)
            if not os.path.exists(tgt) or os.path.islink(tgt):
                continue  # dangling
            if os.path.isdir(tgt):
                shutil.copytree(tgt, p, symlinks=True)
            else:
                shutil.copy2(tgt, p)
    for dirpath, dirnames, filenames in os.walk(base, followlinks=False):
        for name in list(dirnames) + filenames:
            p = os.path.join(dirpath, name)
            if os.path.islink(p):
                os.unlink(p)


def main():
    shutil.rmtree(WORK, ignore_errors=True)
    os.makedirs(WORK)
    stage = os.path.join(WORK, "stage")
    os.makedirs(stage)

    pkgs = load_index()
    order = resolve(pkgs)
    print("Packages:", ", ".join(order))

    for name in order:
        f = pkgs[name]
        deb = os.path.join(WORK, os.path.basename(f["Filename"]))
        fetch(f"{REPO}/{f['Filename']}", deb)
        subprocess.run(["dpkg-deb", "-x", deb, stage], check=True)
        os.unlink(deb)

    dereference(stage)

    usr_src = os.path.join(stage, PREFIX.lstrip("/"))
    if not os.path.isfile(os.path.join(usr_src, "bin", "clang")):
        # clang is usually a symlink to clang-NN; dereference() should have copied it
        cands = [n for n in os.listdir(os.path.join(usr_src, "bin")) if n.startswith("clang")]
        sys.exit(f"usr/bin/clang missing after extraction. bin has: {cands}")

    for d in DROP_DIRS:
        shutil.rmtree(os.path.join(usr_src, d), ignore_errors=True)

    with open(os.path.join(WORK, "PACKAGES.txt"), "w") as fh:
        for n in order:
            fh.write(f"{n} {pkgs[n].get('Version', '?')}\n")

    if os.path.exists(OUT):
        os.unlink(OUT)
    with zipfile.ZipFile(OUT, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        z.write(os.path.join(WORK, "PACKAGES.txt"), "PACKAGES.txt")
        for dirpath, _dirs, files in os.walk(usr_src):
            for fn in files:
                p = os.path.join(dirpath, fn)
                if os.path.islink(p) or not os.path.isfile(p):
                    continue
                z.write(p, os.path.join("usr", os.path.relpath(p, usr_src)))
    print(f"Wrote {OUT}: {os.path.getsize(OUT) / 1e6:.1f} MB")


if __name__ == "__main__":
    main()
