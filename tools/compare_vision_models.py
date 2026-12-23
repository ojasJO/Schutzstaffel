"""Compare local YOLACT LiteRT and YOLO26 segmentation ONNX exports on desktop."""

import argparse
import hashlib
from importlib.metadata import version
import io
import math
from pathlib import Path
from time import perf_counter_ns

import numpy as np
import onnxruntime as ort
from ai_edge_litert.interpreter import Interpreter
from PIL import Image

from import_yolact import ASSETS, FIXTURE, FIXTURE_SHA256, download


def resolve_fixture():
    portrait = Image.open(io.BytesIO(download(FIXTURE, 791555, FIXTURE_SHA256))).convert("RGB")
    pair = Image.new("RGB", (portrait.width * 2, portrait.height))
    pair.paste(portrait, (0, 0))
    pair.paste(portrait.transpose(Image.Transpose.FLIP_LEFT_RIGHT), (portrait.width, 0))
    return {"blank": Image.new("RGB", portrait.size), "one": portrait, "two": pair}


def letterbox(image, side):
    scale = side / max(image.size)
    resized = image.resize(tuple(round(value * scale) for value in image.size), Image.Resampling.BILINEAR)
    boxed = Image.new("RGB", (side, side), (114, 114, 114))
    boxed.paste(resized, ((side - resized.width) // 2, (side - resized.height) // 2))
    return np.asarray(boxed)


def decode(boxes, scores, coefficients, prototypes, threshold):
    # Boxes are normalized xyxy, prototypes are CHW. Reject competing classes before NMS.
    people = np.flatnonzero((scores[0] >= threshold) & (scores.argmax(axis=0) == 0))
    people = people[np.argsort(-scores[0, people], kind="stable")]
    detected = []
    masks = []
    _, height, width = prototypes.shape
    for index in people:
        box = np.clip(boxes[index], 0, 1)
        if not np.isfinite(box).all() or box[2] <= box[0] or box[3] <= box[1]:
            continue
        if detected:
            earlier = np.asarray(detected)
            overlap = np.maximum(0, np.minimum(earlier[:, 2:], box[2:]) - np.maximum(earlier[:, :2], box[:2]))
            intersection = overlap.prod(axis=1)
            union = (earlier[:, 2:] - earlier[:, :2]).prod(axis=1) + (box[2:] - box[:2]).prod() - intersection
            if np.any(intersection / union > 0.5):
                continue
        detected.append(box)
        x1, y1 = np.floor(box[:2] * [width, height]).astype(int)
        x2, y2 = np.ceil(box[2:] * [width, height]).astype(int)
        logits = np.einsum("c,cyx->yx", coefficients[index], prototypes[:, y1:y2, x1:x2])
        masks.append((float(scores[0, index]), round(np.count_nonzero(logits > 0) / (width * height), 4)))
        if len(masks) == 8:
            break
    return masks


def evaluate(name, side, run, fixtures, repeats):
    def percentile(samples, q):
        return round(sorted(samples)[math.ceil(len(samples) * q) - 1], 2)

    for scenario, image in fixtures.items():
        pixels = letterbox(image, side)
        for _ in range(3):
            run(pixels)
        timings = []
        for _ in range(repeats):
            start = perf_counter_ns()
            boxes, scores, coefficients, prototypes, threshold = run(pixels)
            inference_done = perf_counter_ns()
            masks = decode(boxes, scores, coefficients, prototypes, threshold)
            timings.append(((inference_done - start) / 1e6, (perf_counter_ns() - start) / 1e6))
        inference, total = zip(*timings)
        print(f"{name} {scenario}: prep+infer p50/p95 {percentile(inference, .50)}/{percentile(inference, .95)} ms; "
              f"through masks {percentile(total, .50)}/{percentile(total, .95)} ms; "
              f"masks (confidence, fraction of input) {masks}", flush=True)


def yolact(threads):
    runtime = Interpreter(model_path=str(ASSETS / "yolact-edge.tflite"), num_threads=threads)
    runtime.allocate_tensors()
    inputs = runtime.get_input_details()
    outputs = runtime.get_output_details()
    if len(inputs) != 1 or tuple(inputs[0]["shape"]) != (1, 550, 550, 3) or len(outputs) != 4:
        raise ValueError("Unexpected pinned YOLACT tensor contract")

    def run(rgb):
        bgr = (rgb[..., ::-1].astype(np.int16) - 128).astype(np.int8)
        runtime.set_tensor(inputs[0]["index"], bgr[None])
        runtime.invoke()
        boxes, scores, proto, coefficients = (runtime.get_tensor(item["index"])[0] for item in outputs)
        return boxes, scores, coefficients, proto.transpose(2, 0, 1), .2

    return 550, run


def yolo(path, threads):
    options = ort.SessionOptions()
    options.intra_op_num_threads = threads
    options.inter_op_num_threads = 1
    runtime = ort.InferenceSession(str(path), sess_options=options, providers=["CPUExecutionProvider"])
    item, = runtime.get_inputs()
    batch, channels, height, width = item.shape
    if (batch, channels, height == width, item.type) != (1, 3, True, "tensor(float)") or not isinstance(width, int):
        raise ValueError("Expected a static square RGB FP32 ONNX export")
    outputs = runtime.get_outputs()
    if len(outputs) != 2 or outputs[0].shape[1] != 116 or outputs[1].shape[1] != 32:
        raise ValueError("Expected YOLO26 COCO segmentation exported with end2end=False")
    print(f"{path.name} SHA-256 {hashlib.sha256(path.read_bytes()).hexdigest()}", flush=True)

    def run(rgb):
        tensor = np.ascontiguousarray(rgb.transpose(2, 0, 1)[None], dtype=np.float32) / 255
        predictions, proto = runtime.run(None, {item.name: tensor})
        rows = predictions[0].T
        center, dimensions = rows[:, :2], rows[:, 2:4]
        boxes = np.concatenate((center - dimensions / 2, center + dimensions / 2), axis=1) / width
        return boxes, rows[:, 4:84].T, rows[:, 84:], proto[0], .25

    return width, run


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("onnx", type=Path, nargs="*", help="Local YOLO26n-seg FP32 ONNX exports")
    parser.add_argument("--threads", type=int, default=2)
    parser.add_argument("--runs", type=int, default=20)
    args = parser.parse_args()
    if args.threads < 1 or args.runs < 2:
        parser.error("Use at least one thread and two timed iterations")
    print(f"CPU threads={args.threads}, timed runs={args.runs}, "
          f"LiteRT={version('ai-edge-litert')}, ONNX Runtime={ort.__version__}, NumPy={np.__version__}", flush=True)
    fixtures = resolve_fixture()
    for path in args.onnx:
        evaluate(path.name, *yolo(path, args.threads), fixtures, args.runs)
    evaluate("YOLACT", *yolact(args.threads), fixtures, args.runs)


if __name__ == "__main__":
    main()
