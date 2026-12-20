#!/usr/bin/env python3
"""Repackage the built engine APK into the downloadable REA pack.

Input : engine APK (dex + java resources from jadx/apktool/smali deps)
Output: rea-engine-pack.zip  { engine.jar, LICENSES.txt }
        rea-pack-manifest.json { name, version, url, sha256, sizeBytes, minAppVersion }

engine.jar = classes*.dex + java resources (META-INF/services, properties,
android-framework.jar, ...) minus Android packaging (manifest/arsc/res/lib),
signing files, and desktop aapt2 binaries (pack is decode-only).

Smoke asserts (fail the build, never ship a broken pack):
  - classes.dex present
  - META-INF/services/jadx.api.plugins.JadxPlugin present (jadx plugin discovery)
  - android-framework.jar present (apktool resource decode)
  - com.sitara.rea.EngineImpl DEFINED in dex
  - expo.modules.sitaranative.ReaEngine NOT defined in dex (host identity;
    compileOnly — a bundled copy would break interface linkage)
  - no aapt2 entries
"""
import argparse
import hashlib
import json
import struct
import sys
import zipfile
from pathlib import Path

SERVICES_ENTRY = "META-INF/services/jadx.api.plugins.JadxPlugin"
ENGINE_IMPL = "Lcom/sitara/rea/EngineImpl;"
HOST_INTERFACE = "Lexpo/modules/sitaranative/ReaEngine;"

EXCLUDE_PREFIXES = ("res/", "lib/", "assets/", "kotlin/")
EXCLUDE_EXACT = {
    "AndroidManifest.xml",
    "resources.arsc",
    "META-INF/MANIFEST.MF",
    "META-INF/INDEX.LIST",
    "META-INF/DEPENDENCIES",
}
EXCLUDE_SUFFIXES = (".SF", ".DSA", ".RSA", ".EC")


def is_aapt2(name: str) -> bool:
    lower = name.lower()
    return "aapt2" in lower  # keep prebuilt/android-framework.jar


def keep_entry(name: str) -> bool:
    if name.endswith("/"):
        return False
    if name in EXCLUDE_EXACT or name.startswith(EXCLUDE_PREFIXES):
        return False
    if name.startswith("META-INF/") and name.upper().endswith(EXCLUDE_SUFFIXES):
        return False
    if is_aapt2(name):
        return False
    return True


def dex_defined_classes(data: bytes) -> set:
    """Parse a dex file's class_defs -> set of defined class descriptors."""
    if len(data) < 0x70 or not data.startswith(b"dex\n"):
        raise ValueError("not a dex file")
    (string_ids_size, string_ids_off, type_ids_size, type_ids_off,
     _proto_size, _proto_off, _field_size, _field_off,
     _method_size, _method_off, class_defs_size, class_defs_off) = struct.unpack_from(
        "<12I", data, 0x38)

    def read_string(idx: int) -> str:
        (off,) = struct.unpack_from("<I", data, string_ids_off + idx * 4)
        # uleb128 utf16 length, then MUTF-8 bytes null-terminated
        pos = off
        while data[pos] & 0x80:
            pos += 1
        pos += 1
        end = data.index(b"\x00", pos)
        return data[pos:end].decode("utf-8", "replace")

    defined = set()
    for i in range(class_defs_size):
        (class_idx,) = struct.unpack_from("<I", data, class_defs_off + i * 32)
        (descriptor_idx,) = struct.unpack_from("<I", data, type_ids_off + class_idx * 4)
        defined.add(read_string(descriptor_idx))
    return defined


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True, help="built engine APK")
    ap.add_argument("--version", required=True, help="pack version, e.g. 1.0.0")
    ap.add_argument("--tag", required=True, help="release tag, e.g. rea-v1.0.0")
    ap.add_argument("--out", default="dist", help="output directory")
    ap.add_argument("--repo", default="musedecide-sketch/sitara-rea-pack")
    ap.add_argument("--min-app-version", default="1.0.0")
    args = ap.parse_args()

    apk_path = Path(args.apk)
    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    licenses = Path(__file__).resolve().parent.parent / "licenses" / "LICENSES.txt"

    with zipfile.ZipFile(apk_path) as apk:
        entries = {info.filename: apk.read(info.filename)
                   for info in apk.infolist() if keep_entry(info.filename)}

    dex_names = sorted(n for n in entries
                       if n.startswith("classes") and n.endswith(".dex"))
    assert dex_names, "FAIL: no classes*.dex in engine APK"
    assert SERVICES_ENTRY in entries, \
        f"FAIL: {SERVICES_ENTRY} missing — jadx would find no dex-input plugin"
    framework = [n for n in entries if n.endswith("android-framework.jar")]
    assert framework, "FAIL: android-framework.jar missing — apktool decode would break"
    assert not any(is_aapt2(n) for n in entries), "FAIL: aapt2 entry survived filtering"

    defined = set()
    for name in dex_names:
        defined |= dex_defined_classes(entries[name])
    assert ENGINE_IMPL in defined, "FAIL: EngineImpl not defined in dex (shrunk away?)"
    assert HOST_INTERFACE not in defined, \
        "FAIL: host ReaEngine interface bundled in pack — must stay compileOnly"

    engine_jar = out_dir / "engine.jar"
    with zipfile.ZipFile(engine_jar, "w", zipfile.ZIP_DEFLATED) as jar:
        for name in sorted(entries):
            jar.writestr(name, entries[name])

    pack_zip = out_dir / "rea-engine-pack.zip"
    with zipfile.ZipFile(pack_zip, "w", zipfile.ZIP_DEFLATED) as pack:
        pack.write(engine_jar, "engine.jar")
        if licenses.exists():
            pack.write(licenses, "LICENSES.txt")
        pack.writestr("pack.json", json.dumps({
            "name": "Sitara REA Engine Pack",
            "version": args.version,
            "engine": "jadx 1.5.6 + apktool 3.0.3 (decode-only) + Google smali 3.0.9",
            "minApi": 26,
        }, indent=2))

    sha256 = hashlib.sha256(pack_zip.read_bytes()).hexdigest()
    manifest = {
        "name": "Sitara REA Engine Pack",
        "version": args.version,
        # Pinned-tag URL (never 'latest' for the zip itself; the app fetches
        # this manifest via releases/latest/download/rea-pack-manifest.json).
        "url": f"https://github.com/{args.repo}/releases/download/{args.tag}/rea-engine-pack.zip",
        "sha256": sha256,
        "sizeBytes": pack_zip.stat().st_size,
        "minAppVersion": args.min_app_version,
    }
    (out_dir / "rea-pack-manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")

    print(f"engine.jar : {engine_jar.stat().st_size / 1e6:.1f} MB "
          f"({len(dex_names)} dex, {len(entries)} entries, {len(defined)} classes)")
    print(f"pack zip   : {pack_zip.stat().st_size / 1e6:.1f} MB  sha256={sha256}")
    print(f"manifest   : {json.dumps(manifest)}")
    print("smoke asserts: OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
