#!/usr/bin/env python3
"""Validate an aligned, unsigned ZhViewer APK before upload or local signing."""
import re
import struct
import subprocess
import sys
import zipfile
from pathlib import Path

ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64"}
if len(sys.argv) != 4 or sys.argv[2] not in ABIS | {"universal"}:
    raise SystemExit("Usage: verify-apk-properties.py APK ABI BUILD_TOOLS_DIR")
apk, abi, tools = Path(sys.argv[1]), sys.argv[2], Path(sys.argv[3])

def fail(reason):
    raise ValueError(reason)

try:
    with apk.open("rb") as f:
        f.seek(0, 2)
        size = f.tell()
        f.seek(max(0, size - 65557))
        tail = f.read()
        eocd = tail.rfind(b"PK\x05\x06")
        if eocd < 0 or eocd + 22 > len(tail):
            fail("missing ZIP end record")
        _, disk, cd_disk, entries_disk, entries, cd_size, cd_offset, comment = struct.unpack_from("<4s4H2LH", tail, eocd)
        eocd_pos = size - len(tail) + eocd
        if (eocd + 22 + comment != len(tail) or disk != 0 or cd_disk != 0 or
                entries != entries_disk or entries == 0xffff or cd_offset == 0xffffffff or
                cd_size == 0xffffffff or cd_offset + cd_size != eocd_pos):
            fail("unsupported or inconsistent ZIP layout")
        if cd_offset >= 16:
            f.seek(cd_offset - 16)
            if f.read(16) == b"APK Sig Block 42":
                fail("APK signing block present")
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        if len(names) != len(set(names)):
            fail("duplicate ZIP entries")
        native_abis = {m.group(1) for name in names if (m := re.fullmatch(r"lib/([^/]+)/[^/]+\.so", name))}
        expected = ABIS if abi == "universal" else {abi}
        if native_abis != expected:
            fail("unexpected native library ABI set")
        for name in names:
            if re.fullmatch(r"META-INF/(?:[^/]+\.(?:SF|RSA|DSA|EC)|SIG-[^/]+)", name, re.I):
                fail("JAR signature entry present")
        if z.testzip() is not None:
            fail("corrupt ZIP entry")
    subprocess.run([str(tools / "zipalign"), "-c", "-P", "16", "4", str(apk)], check=True, stdout=subprocess.DEVNULL)
    verified = subprocess.run([str(tools / "apksigner"), "verify", str(apk)], capture_output=True, text=True)
    if verified.returncode == 0:
        fail("APK verifies as signed")
    # Accept only the known diagnostic for an unsigned APK; tool failures and
    # other verification errors must never be mistaken for an unsigned file.
    diagnostic = (verified.stdout + verified.stderr).splitlines()
    if verified.returncode != 1 or diagnostic != ["DOES NOT VERIFY", "ERROR: Missing META-INF/MANIFEST.MF"]:
        fail("apksigner failed or returned an unexpected verification result")
    result = subprocess.run([str(tools / "aapt"), "dump", "badging", str(apk)], check=True, capture_output=True, text=True)
    packages = [line for line in result.stdout.splitlines() if line.startswith("package: ")]
    native = [line for line in result.stdout.splitlines() if line.startswith("native-code:")]
    if len(packages) != 1 or len(native) != 1:
        fail("missing or duplicate package/native metadata")
    pairs = re.findall(r"(?<![A-Za-z0-9_])(name|versionCode|versionName)='([^']*)'", packages[0])
    fields = dict(pairs)
    if len(pairs) != 3 or fields != {"name": "org.moedog.ehviewer", "versionCode": "180043", "versionName": "1.8.14-zh.28"}:
        fail("unexpected application identity or version")
    if not re.fullmatch(r"native-code:(?: '[A-Za-z0-9_-]+')+", native[0]):
        fail("malformed native ABI metadata")
    arches = re.findall(r"'([^']+)'", native[0])
    if len(arches) != len(expected) or set(arches) != expected:
        fail("unexpected native ABI set")
    print(result.stdout, end="")
except (OSError, ValueError, zipfile.BadZipFile, subprocess.CalledProcessError) as error:
    raise SystemExit(str(error))
