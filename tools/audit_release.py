"""Check a built Camera Match APK. Run with Python 3.10+ and Android build tools."""

import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile

from import_rtmdet import ASSETS, GRAPH, MANIFEST, NOTICES, WEIGHTS, validate


ROOT = Path(__file__).resolve().parents[1]
MEDIA = (".glb", ".ogg", ".wav", ".jpg", ".webp", ".bin")


def known_media():
    """Checksums of the repository's models, pictures and sounds. The notices must name each borrowed one."""
    notices = (ROOT / "THIRD_PARTY_NOTICES.md").read_text(encoding="utf-8")
    known = {}
    assets = ROOT / "presentation/src/main/assets"
    for path in (*(ROOT / "presentation/src/main").rglob("*"), *(ROOT / "app/src/main/res/raw").glob("*")):
        if path.suffix in MEDIA:
            entries = [path.name, path.stem]
            if path.suffix in (".jpg", ".webp") and path.is_relative_to(assets):
                # The notices list painted skins and small pictures of the models by folder.
                entries.append(f"assets/{path.relative_to(assets).parts[0]}/")
            if not any(f"`{entry}`" in notices for entry in entries):
                raise ValueError(f"{path.name} has no entry in THIRD_PARTY_NOTICES.md")
            known[hashlib.sha256(path.read_bytes()).hexdigest()] = path.name
    for path in (*(ROOT / "app/src/main/res/drawable-nodpi").iterdir(), ASSETS / WEIGHTS):
        known[hashlib.sha256(path.read_bytes()).hexdigest()] = path.name
    return known


def audit(apk, aapt):
    manifest = subprocess.check_output([aapt, "dump", "badging", apk], encoding="utf-8")
    if "package: name='dev.cameramatch.app'" not in manifest or "targetSdkVersion:'36'" not in manifest:
        raise ValueError("Unexpected package or target SDK")
    if "application-debuggable" in manifest or "application-testOnly" in manifest:
        raise ValueError("Debug or test application")

    with ZipFile(apk) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError("Duplicate APK entries")
        for library in ("libcamera_match_yuv.so", "libcamera_match_ncnn.so"):
            if f"lib/arm64-v8a/{library}" not in names:
                raise ValueError(f"Missing {library} for arm64")
        prefix = "assets/models/"
        metadata = (ASSETS / MANIFEST).read_bytes()
        if archive.read(prefix + MANIFEST) != metadata:
            raise ValueError("Packaged model metadata differs from the repository")
        props = dict(line.split("=", 1) for line in metadata.decode().splitlines()
                     if line and not line.startswith("#"))
        for kind, name in (("graph", GRAPH), ("weights", WEIGHTS)):
            validate(archive.read(prefix + name), int(props[f"{kind}_bytes"]), props[f"{kind}_sha256"], name)
        for _, name, size, digest in NOTICES:
            validate(archive.read(prefix + name), size, digest, name)

        # Release builds may shorten resource names, so compare contents.
        media = known_media()
        for name in names:
            if name.startswith(("assets/", "res/")) and name.lower().endswith(MEDIA) and \
                    hashlib.sha256(archive.read(name)).hexdigest() not in media:
                raise ValueError(f"{name} is not one of the repository's models, pictures or sounds")

        dex_count = 0
        for name in names:
            if name.lower().endswith((".jks", ".keystore", ".p12", ".pfx", ".key", ".env", "google-services.json")):
                raise ValueError(f"Unexpected credential file in {name}")
            data = archive.read(name)
            if re.search(rb"-----BEGIN [A-Z ]*PRIVATE KEY-----|AIza[0-9A-Za-z_-]{35}|gh[pousr]_[a-zA-Z0-9]{36}", data):
                raise ValueError(f"Possible credential in {name}")
            if not re.fullmatch(r"classes\d*\.dex", name):
                continue
            dex_count += 1
            for marker in (b"VisionBenchmark", b"YuvPackingBenchmark", b"PersonModelBenchmark", b"FakeVision", b"FakeDetector", b"DebugTarget", b"selectDebugTarget",
                           b"TrustAllCerts", b"InsecureTrustManager", b"FirebaseModelDownloader",
                           b"org/bouncycastle/est/jcajce/JcaJceUtils",
                           b"com/google/android/gms/tflite", b"org/tensorflow/lite", b"com/google/ai/edge/litert"):
                if marker in data:
                    raise ValueError(f"Review {marker.decode()} in {name}")
        if not dex_count:
            raise ValueError("Missing Android code")
    print(f"Passed release checks for {apk} ({dex_count} DEX files)")
    print("Model SHA-256:", props["weights_sha256"])
    print("APK SHA-256:", hashlib.sha256(apk.read_bytes()).hexdigest())


if __name__ == "__main__":
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT", ""))
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--aapt", type=Path, default=sdk / "build-tools/36.0.0" /
                        ("aapt.exe" if os.name == "nt" else "aapt"))
    args = parser.parse_args()
    try:
        audit(args.apk, args.aapt)
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError) as error:
        raise SystemExit(str(error)) from error
