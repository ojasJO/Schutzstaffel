"""Measure on-device vision or summarize CameraTiming logs from a debug APK."""

import argparse
import math
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory


def summarize(path):
    pattern = re.compile(
        r"([A-Z]+) input=(\d+x\d+) native=(true|false) clock=(capture|arrival) age_us=(\d+) "
        r"before_analysis_us=(-?\d+) preprocess_us=(\d+) "
        r"inference_us=(\d+) decode_us=(\d+) appearance_us=(\d+) delivery_us=(\d+)(?: people=(\d+))?"
    )
    groups, people = {}, {}
    data = path.read_bytes()
    encoding = "utf-16" if data.startswith((b"\xff\xfe", b"\xfe\xff")) else "utf-8-sig"
    for row in pattern.finditer(data.decode(encoding, errors="replace")):
        group = row[1], row[2], row[3], row[4]
        groups.setdefault(group, []).append(tuple(map(int, row.groups()[4:11])))
        if row[12]:
            people.setdefault(group, []).append(int(row[12]))
    if not groups:
        raise SystemExit(f"No CameraTiming samples found in {path}")
    for group, samples in sorted(groups.items()):
        backend, size, native, clock = group
        fresh = sum(row[0] <= 100_000 for row in samples)
        print(f"{backend} input={size} native={native} clock={clock} samples={len(samples)} fresh={fresh}/{len(samples)}")
        for label, column in zip(
            ("age", "before analysis", "preprocess", "inference", "decode", "appearance", "delivery"), zip(*samples)
        ):
            values = sorted(column)
            p50 = values[math.ceil(len(values) * .50) - 1] / 1000
            p95 = values[math.ceil(len(values) * .95) - 1] / 1000
            print(f"  {label:<12} p50={p50:.3f} ms  p95={p95:.3f} ms")
        if counts := people.get(group):
            print(f"  people       none={counts.count(0)} one={counts.count(1)} more={sum(n > 1 for n in counts)}")


def compare(output):
    """The phone must find the same people as this computer in the same picture."""
    from import_rtmdet import decode, infer, two_people

    expected = [(score, int(mask.sum())) for score, mask in decode(*infer(two_people()))]
    found = [tuple(map(float, person.split(":"))) for person in re.search(r"people=(\S+)", output)[1].split(";")]
    if len(found) != len(expected) or any(
            abs(score - right) > .03 or abs(cells - size) > .03 * size
            for (score, cells), (right, size) in zip(found, expected)):
        raise SystemExit(f"Expected {expected}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("profiles", nargs="*", metavar="PROFILE", help="a number of threads from 1 to 8, or preprocess")
    parser.add_argument("--serial", help="ADB device serial")
    parser.add_argument("--timing-log", type=Path, help="Summarize saved Android CameraTiming log")
    args = parser.parse_args()
    if args.timing_log:
        if args.profiles:
            parser.error("Choose --timing-log or one or more benchmark profiles")
        summarize(args.timing_log)
        return
    if not args.profiles or not all(re.fullmatch("[1-8]|preprocess", profile) for profile in args.profiles):
        parser.error("Choose a valid benchmark profile or pass --timing-log")

    adb = ["adb", "-s", args.serial] if args.serial else ["adb"]
    package = "dev.cameramatch.app"
    remote = "/data/local/tmp/cam-match-people.bgr"
    needs_picture = any(profile != "preprocess" for profile in args.profiles)
    try:
        if needs_picture:
            from import_rtmdet import two_people

            with TemporaryDirectory() as folder:
                local = Path(folder) / "people.bgr"
                local.write_bytes(two_people().tobytes("raw", "BGR"))
                subprocess.run([*adb, "push", local, remote], check=True)
            subprocess.run([*adb, "shell", f"run-as {package} sh -c "
                            f"'mkdir -p files && cat {remote} > files/people.bgr'"], check=True)
        power_saving = subprocess.check_output(
            [*adb, "shell", "settings", "get", "global", "low_power"], text=True, timeout=20).strip()
        if power_saving == "1":
            print("Warning: power saving is on and slows the phone. Turn it off and repeat the run.", flush=True)
        for profile in args.profiles:
            output = subprocess.check_output(
                [*adb, "shell", "am", "instrument", "-w", "-e", "profile", profile, package + "/.VisionBenchmark"],
                text=True, timeout=120)
            print(output, flush=True)
            if "INSTRUMENTATION_CODE: -1" not in output:
                raise SystemExit(f"{profile} failed")
            if profile != "preprocess":
                compare(output)
    finally:
        if needs_picture:
            subprocess.run([*adb, "shell", "rm", "-f", remote])
            subprocess.run([*adb, "shell", "run-as", package, "rm", "-f", "files/people.bgr"])


if __name__ == "__main__":
    main()
