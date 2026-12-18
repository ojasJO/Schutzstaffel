"""Verify or restore the pinned Android vision model and its license notices."""

import argparse
import hashlib
import io
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.request import urlopen


ASSETS = Path(__file__).resolve().parents[1] / "vision/src/main/assets/models"
FIXTURE = (
    "https://raw.githubusercontent.com/scikit-image/scikit-image/"
    "v0.24.0/skimage/data/astronaut.png"
)
FIXTURE_SHA256 = "88431cd9653ccd539741b555fb0a46b61558b301d4110412b5bc28b5e3ea6cb5"
NOTICES = (
    ("LICENSE", "NXP-LICENSE.txt", 1061,
     "b04ea36b5aa92fac8b9efaf9b7d0544ada54f058522cc9e5c4ecd7c9f5b088c0"),
    ("MODEL_LICENSE", "YOLACT-EDGE-MODEL-LICENSE.txt", 1094,
     "aff8ba9e2a7681acd5f5df6d6bbf784d9f95343465f03c3a4ead155abaae696a"),
)


def validate(data, size, digest, name):
    if len(data) != size or hashlib.sha256(data).hexdigest() != digest:
        raise ValueError(f"Size or SHA-256 mismatch for {name}")


def download(url, size, digest):
    with urlopen(url, timeout=60) as response:
        data = response.read(size + 1)
    validate(data, size, digest, url)
    return data


def verify_or_fetch(url, name, size, digest, fetch):
    path = ASSETS / name
    try:
        validate(path.read_bytes(), size, digest, name)
    except (FileNotFoundError, ValueError):
        if not fetch:
            raise ValueError(f"{path} is missing or invalid. Run with --fetch.") from None
        data = download(url, size, digest)
        with TemporaryDirectory(dir=ASSETS) as directory:
            pending = Path(directory) / name
            pending.write_bytes(data)
            pending.replace(path)
    print(f"Verified {name} ({size} bytes, SHA-256 {digest})")


def cpu_smoke_test(model, manifest):
    try:
        from ai_edge_litert.interpreter import Interpreter
        import numpy as np
        from PIL import Image
    except ImportError as error:
        raise ValueError(
            "Install tools/yolact-smoke-requirements.txt to run --smoke-test."
        ) from error

    interpreter = Interpreter(model_path=str(model), num_threads=4)
    interpreter.allocate_tensors()
    input_tensor, = interpreter.get_input_details()
    outputs = interpreter.get_output_details()
    input_shape = tuple(map(int, manifest["input_shape"].split(",")))
    output_shapes = [
        tuple(map(int, shape.split(","))) for shape in manifest["output_shapes"].split(";")
    ]
    scale, zero_point = input_tensor["quantization"]
    if (tuple(input_tensor["shape"]) != input_shape
            or input_tensor["dtype"] != np.int8
            or (scale, zero_point) != (1.0, -128)
            or [tuple(tensor["shape"]) for tensor in outputs] != output_shapes
            or any(tensor["dtype"] != np.float32 for tensor in outputs)):
        raise ValueError("LiteRT tensors do not match the YOLACT decoder contract")

    def infer(rgb):
        # The publisher's inference example reverses RGB before invoking the graph.
        bgr = rgb[..., ::-1].astype(np.int16)
        quantized = (bgr + zero_point).astype(np.int8)
        interpreter.set_tensor(input_tensor["index"], quantized[None])
        interpreter.invoke()
        return [interpreter.get_tensor(tensor["index"])[0] for tensor in outputs]

    height, width = input_shape[1:3]
    blank_scores = infer(np.zeros((height, width, 3), dtype=np.uint8))[1]
    if float(blank_scores[0].max()) >= 0.2:
        raise ValueError("Blank fixture produced a person candidate")

    portrait = download(FIXTURE, 791555, FIXTURE_SHA256)
    with Image.open(io.BytesIO(portrait)) as source:
        rgb = np.asarray(source.convert("RGB").resize((width, height), Image.Resampling.BILINEAR))
    boxes, scores, prototypes, coefficients = infer(rgb)
    query = int(np.argmax(scores[0]))
    score = float(scores[0, query])
    if score < 0.90 or int(np.argmax(scores[:, query])) != 0:
        raise ValueError("The public-domain person fixture lost its reference detection")

    mask_height, mask_width = prototypes.shape[:2]
    x1, y1, x2, y2 = (
        boxes[query] * [mask_width, mask_height, mask_width, mask_height]
    ).astype(int)
    mask = np.zeros((mask_height, mask_width), dtype=bool)
    mask[y1:y2, x1:x2] = (prototypes[y1:y2, x1:x2] @ coefficients[query]) > 0.0
    area = int(mask.sum())
    if not (7300 <= area <= 8300 and mask[55, 70] and not mask[5, 130]):
        raise ValueError(f"Person mask differs from reference geometry (area {area})")
    print(f"LiteRT CPU smoke passed (blank below threshold, person {score:.4f}, {area} mask cells)")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fetch", action="store_true", help="Restore missing or invalid assets")
    parser.add_argument("--smoke-test", action="store_true", help="Run optional desktop LiteRT fixtures")
    args = parser.parse_args()
    manifest = dict(
        line.split("=", 1)
        for line in (ASSETS / "yolact-edge.properties").read_text(encoding="utf-8").splitlines()
        if line and not line.startswith("#")
    )
    base = manifest["source"]
    revision = manifest["revision"]
    model_path = "assets/quantized_tflite_model/YOLACT-Edge.tflite"
    model_name = "yolact-edge.tflite"
    verify_or_fetch(
        f"{base}/resolve/{revision}/{model_path}", model_name,
        int(manifest["bytes"]), manifest["sha256"], args.fetch,
    )
    for source, local, size, digest in NOTICES:
        verify_or_fetch(f"{base}/raw/{revision}/{source}", local, size, digest, args.fetch)
    if args.smoke_test:
        cpu_smoke_test(ASSETS / model_name, manifest)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError) as error:
        raise SystemExit(str(error)) from error
