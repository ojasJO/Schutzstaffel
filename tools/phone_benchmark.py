"""Measure on-device vision or summarize CameraTiming logs from a debug APK."""

import argparse
import io
import math
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory

from import_yolact import FIXTURE, FIXTURE_SHA256, download


def summarize(path):
    pattern = re.compile(
        r"(CPU|GPU) native=(true|false) clock=(capture|arrival) age_us=(\d+) "
        r"before_analysis_us=(-?\d+) preprocess_us=(\d+) "
        r"inference_us=(\d+) decode_us=(\d+) appearance_us=(\d+) delivery_us=(\d+)"
    )
    groups = {}
    data = path.read_bytes()
    encoding = "utf-16" if data.startswith((b"\xff\xfe", b"\xfe\xff")) else "utf-8-sig"
    for row in pattern.finditer(data.decode(encoding, errors="replace")):
        groups.setdefault(row.group(1, 2, 3), []).append(tuple(map(int, row.groups()[3:])))
    if not groups:
        raise SystemExit(f"No CameraTiming samples found in {path}")
    for (backend, native, clock), samples in sorted(groups.items()):
        fresh = sum(row[0] <= 100_000 for row in samples)
        print(f"{backend} native={native} clock={clock} samples={len(samples)} fresh={fresh}/{len(samples)}")
        for label, column in zip(
            ("age", "before analysis", "preprocess", "inference", "decode", "appearance", "delivery"), zip(*samples)
        ):
            values = sorted(column)
            p50 = values[math.ceil(len(values) * .50) - 1] / 1000
            p95 = values[math.ceil(len(values) * .95) - 1] / 1000
            print(f"  {label:<12} p50={p50:.3f} ms  p95={p95:.3f} ms")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    profiles = ("cpu2", "cpu4", "plain", "nnapi", "gpu", "preprocess")
    parser.add_argument("profiles", nargs="*", metavar="PROFILE", help=", ".join(profiles))
    parser.add_argument("--serial", help="ADB device serial")
    parser.add_argument("--timing-log", type=Path, help="Summarize saved Android CameraTiming log")
    args = parser.parse_args()
    if args.timing_log:
        if args.profiles:
            parser.error("Choose --timing-log or one or more benchmark profiles")
        summarize(args.timing_log)
        return
    if not args.profiles or any(profile not in profiles for profile in args.profiles):
        parser.error("Choose a valid benchmark profile or pass --timing-log")

    adb = ["adb", "-s", args.serial] if args.serial else ["adb"]
    package = "dev.cameramatch.app"
    remote = "/data/local/tmp/cam-match-person.bgr"
    needs_fixture = any(profile != "preprocess" for profile in args.profiles)
    try:
        if needs_fixture:
            from PIL import Image

            with TemporaryDirectory() as tmp:
                fixture = Path(tmp) / "person.bgr"
                with Image.open(io.BytesIO(download(FIXTURE, 791555, FIXTURE_SHA256))) as source:
                    image = source.convert("RGB").resize((550, 550), Image.Resampling.BILINEAR)
                    fixture.write_bytes(image.tobytes("raw", "BGR").translate(bytes(i ^ 128 for i in range(256))))
                subprocess.run([*adb, "push", fixture, remote], check=True)
                subprocess.run([*adb, "shell", f"run-as {package} sh -c "
                                f"'mkdir -p files && cat {remote} > files/person.bgr'"], check=True)
        for profile in args.profiles:
            output = subprocess.check_output(
                [*adb, "shell", "am", "instrument", "-w", "-e", "profile", profile,
                 package + "/.VisionBenchmark"], text=True, timeout=120,
            )
            print(output, flush=True)
            if "valid=true" not in output or "INSTRUMENTATION_CODE: -1" not in output:
                raise SystemExit(f"{profile} did not pass the reference checks")
    finally:
        if needs_fixture:
            subprocess.run([*adb, "shell", "rm", "-f", remote])
            subprocess.run([*adb, "shell", "run-as", package, "rm", "-f", "files/person.bgr"])


if __name__ == "__main__":
    main()
