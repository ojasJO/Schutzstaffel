"""Run one LiteRT profile on the installed debug APK. Requires adb and Pillow."""

import argparse
import io
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

from PIL import Image
from import_yolact import FIXTURE, FIXTURE_SHA256, download


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("profiles", nargs="+", choices=["cpu2", "cpu4", "plain", "nnapi", "gpu"])
    args = parser.parse_args()
    package = "dev.cameramatch.app"
    remote = "/data/local/tmp/cam-match-person.bgr"
    with TemporaryDirectory() as tmp:
        fixture = Path(tmp) / "person.bgr"
        with Image.open(io.BytesIO(download(FIXTURE, 791555, FIXTURE_SHA256))) as source:
            image = source.convert("RGB").resize((550, 550), Image.Resampling.BILINEAR)
            fixture.write_bytes(image.tobytes("raw", "BGR").translate(bytes(i ^ 128 for i in range(256))))
        subprocess.run(["adb", "push", fixture, remote], check=True)
        try:
            subprocess.run(["adb", "shell", f"run-as {package} sh -c "
                            f"'mkdir -p files && cat {remote} > files/person.bgr'"], check=True)
            for profile in args.profiles:
                output = subprocess.check_output(
                    ["adb", "shell", "am", "instrument", "-w", "-e", "profile", profile,
                     package + "/.VisionBenchmark"], text=True, timeout=120)
                print(output, flush=True)
                if "valid=true" not in output or "INSTRUMENTATION_CODE: -1" not in output:
                    raise SystemExit(f"{profile} did not pass the reference checks")
        finally:
            subprocess.run(["adb", "shell", "rm", "-f", remote])
            subprocess.run(["adb", "shell", "run-as", package, "rm", "-f", "files/person.bgr"])


if __name__ == "__main__":
    main()
