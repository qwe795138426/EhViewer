#!/usr/bin/env python3
"""Check an Actions artifact against its exact manifest and a separately trusted commit."""
import hashlib
import os
from pathlib import Path
import re
import sys

if len(sys.argv) != 3 or not re.fullmatch(r"[0-9a-f]{40}", sys.argv[2]):
    raise SystemExit("Usage: verify-cloud-output.py CLOUD_OUTPUT TRUSTED_COMMIT_SHA")
root = Path(sys.argv[1])
expected = {"COMMIT", "UNSIGNED.txt", "mapping.txt"}
for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "universal"):
    expected.update((f"{abi}-badging.txt", f"zhviewer-{abi}-unsigned-aligned.apk"))

def read_regular(name):
    fd = os.open(root / name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    try:
        import stat
        if not stat.S_ISREG(os.fstat(fd).st_mode):
            raise ValueError(f"not a regular file: {name}")
        with os.fdopen(fd, "rb") as f:
            fd = -1
            return f.read()
    finally:
        if fd >= 0:
            os.close(fd)

try:
    manifest = read_regular("SHA256SUMS").decode("ascii").splitlines()
    hashes = {}
    for line in manifest:
        m = re.fullmatch(r"([0-9a-f]{64})  \./([^/]+)", line)
        if not m or m[2] not in expected or m[2] in hashes:
            raise ValueError("invalid, duplicate, or unexpected manifest entry")
        hashes[m[2]] = m[1]
    if set(hashes) != expected:
        raise ValueError("manifest does not cover every required artifact")
    if set(p.name for p in root.iterdir()) != expected | {"SHA256SUMS"}:
        raise ValueError("artifact directory contains missing or unexpected files")
    for name in sorted(expected):
        contents = read_regular(name)
        if hashlib.sha256(contents).hexdigest() != hashes[name]:
            raise ValueError(f"digest mismatch: {name}")
        if name == "COMMIT" and contents != (sys.argv[2] + "\n").encode("ascii"):
            raise ValueError("commit does not match the independently trusted SHA")
        if name == "UNSIGNED.txt" and contents != b"UNSIGNED: do not install as an upgrade. Sign locally using the documented process.\n":
            raise ValueError("unexpected unsigned marker")
    print("All required artifact hashes and trusted commit verified")
except (OSError, UnicodeError, ValueError) as error:
    raise SystemExit(str(error))
