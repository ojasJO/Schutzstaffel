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
        r"(CPU|GPU)(?: input=(\d+x\d+))? native=(true|false) clock=(capture|arrival) age_us=(\d+) "
        r"before_analysis_us=(-?\d+) preprocess_us=(\d+) "
        r"inference_us=(\d+) decode_us=(\d+) appearance_us=(\d+) delivery_us=(\d+)(?: people=(\d+))?"
    )
    groups, people = {}, {}
    data = path.read_bytes()
    encoding = "utf-16" if data.startswith((b"\xff\xfe", b"\xfe\xff")) else "utf-8-sig"
    for row in pattern.finditer(data.decode(encoding, errors="replace")):
        group = row[1], row[2] or "550x550", row[3], row[4]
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


def fixture_input(width, height):
    """Letterbox the pinned portrait as the camera path does and quantize it to signed BGR."""
    from PIL import Image

    with Image.open(io.BytesIO(download(FIXTURE, 791555, FIXTURE_SHA256))) as source:
        side = min(width, height)
        image = Image.new("RGB", (width, height), (114, 114, 114))
        image.paste(source.convert("RGB").resize((side, side), Image.Resampling.BILINEAR),
                    ((width - side) // 2, (height - side) // 2))
    return image.tobytes("raw", "BGR").translate(bytes(i ^ 128 for i in range(256)))


def desktop_reference(model, pixels, width, height):
    """Person score and mask area for the same model and tensor on this computer."""
    from ai_edge_litert.interpreter import Interpreter
    import numpy as np

    interpreter = Interpreter(model_content=model, num_threads=4)
    interpreter.allocate_tensors()
    source, = interpreter.get_input_details()
    interpreter.set_tensor(source["index"], np.frombuffer(pixels, np.int8).reshape(1, height, width, 3))
    interpreter.invoke()
    boxes, scores, prototypes, coefficients = (
        interpreter.get_tensor(output["index"])[0] for output in interpreter.get_output_details())
    best = int(scores[0].argmax())
    rows, columns = prototypes.shape[:2]
    scale = np.array([columns / width, rows / height] * 2) * 550
    left, top, right, bottom = np.clip((boxes[best] * scale).astype(int), 0, [columns, rows] * 2)
    area = int((prototypes[top:bottom, left:right] @ coefficients[best] > 0).sum())
    return float(scores[0, best]), area


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    profiles = ("cpu2", "cpu4", "plain", "nnapi", "gpu", "preprocess")
    parser.add_argument("profiles", nargs="*", metavar="PROFILE", help=", ".join(profiles))
    parser.add_argument("--candidate", metavar="WIDTHxHEIGHT",
                        help="Derive this input size, install it in the debug app and compare it with the desktop")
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
    width = height = 550
    if args.candidate:
        size = re.fullmatch(r"(\d{2,3})x(\d{2,3})", args.candidate)
        if not size or not needs_fixture:
            parser.error("Pass --candidate as WIDTHxHEIGHT with an inference profile")
        width, height = map(int, size.groups())
    try:
        if needs_fixture:
            pixels = fixture_input(width, height)
            files = {"person.bgr": pixels}
            if args.candidate:
                from resize_yolact import derive

                model = derive(width, height)
                files[f"yolact-edge-{args.candidate}.tflite"] = model
                expected_score, expected_area = desktop_reference(model, pixels, width, height)
                print(f"desktop input={args.candidate} score={expected_score:.4f} area={expected_area}")
            with TemporaryDirectory() as tmp:
                for name, data in files.items():
                    local = Path(tmp) / name
                    local.write_bytes(data)
                    subprocess.run([*adb, "push", local, remote], check=True)
                    subprocess.run([*adb, "shell", f"run-as {package} sh -c "
                                    f"'mkdir -p files && cat {remote} > files/{name}'"], check=True)
        power_saving = subprocess.check_output(
            [*adb, "shell", "settings", "get", "global", "low_power"], text=True, timeout=20).strip()
        if power_saving == "1":
            print("Warning: power saving is on and slows the phone. Turn it off and repeat the run.", flush=True)
        for profile in args.profiles:
            output = subprocess.check_output(
                [*adb, "shell", "am", "instrument", "-w", "-e", "profile", profile,
                 *(["-e", "candidate", args.candidate] if args.candidate else []),
                 package + "/.VisionBenchmark"], text=True, timeout=120,
            )
            print(output, flush=True)
            if "valid=true" not in output or "INSTRUMENTATION_CODE: -1" not in output:
                raise SystemExit(f"{profile} did not pass the reference checks")
            if args.candidate:
                found = re.search(r"score=([\d.]+) area=(\d+)", output)
                score, area = float(found[1]), int(found[2])
                if abs(score - expected_score) > .03 or abs(area - expected_area) > .05 * expected_area:
                    raise SystemExit(f"{profile} differs from the desktop run of the same model")
    finally:
        if needs_fixture:
            subprocess.run([*adb, "shell", "rm", "-f", remote])
            subprocess.run([*adb, "shell", "run-as", package, "rm", "-f", "files/person.bgr"])


if __name__ == "__main__":
    main()
