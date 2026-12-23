"""Compare derived YOLACT-Edge input sizes on synthetic landscape camera frames.

Pastes two pinned public photos into 1280x590 frames at several heights and positions, then applies the
app's nearest-pixel sampling, person threshold, overlap rule and single-person duel rule. The results rank
input sizes against each other. They do not measure accuracy on a phone or with real players.
Install tools/yolact-smoke-requirements.txt first.
"""

import argparse
from concurrent.futures import ThreadPoolExecutor
import io
from pathlib import Path
import time

from ai_edge_litert.interpreter import Interpreter
import numpy as np
from PIL import Image

from import_yolact import FIXTURE, FIXTURE_SHA256, download
from resize_yolact import derive

FULL_BODY = "https://storage.googleapis.com/mediapipe-assets/pose.jpg"
FULL_BODY_SHA256 = "c8a830ed683c0276d713dd5aeda28f415f10cd6291972084a40d0d8b934ed62b"
WIDTH, HEIGHT = 1280, 590
FULL_HEIGHTS = (1.1, .8, .56, .42, .35, .28, .22, .17)
BUST_HEIGHTS = (.9, .6, .4, .25)
POSITIONS = ((.5, .5), (.23, .6), (.77, .4), (.36, .45))


class Profile:
    def __init__(self, width, height):
        self.width, self.height = width, height
        self.interpreter = Interpreter(model_content=derive(width, height), num_threads=2)
        self.interpreter.allocate_tensors()

    def place(self, frame_width, frame_height):
        scale = min(self.width / frame_width, self.height / frame_height)
        return scale, (self.width - frame_width * scale) / 2, (self.height - frame_height * scale) / 2

    def people(self, frame):
        """Return one mask per person, following YolactDecoder."""
        rows, columns = frame.shape[:2]
        scale, left, top = self.place(columns, rows)
        x = np.floor((np.arange(self.width) + .5 - left) / scale).astype(int)
        y = np.floor((np.arange(self.height) + .5 - top) / scale).astype(int)
        inside = ((y >= 0) & (y < rows))[:, None] & ((x >= 0) & (x < columns))[None]
        pixels = np.full((self.height, self.width, 3), 114, np.uint8)
        pixels[inside] = frame[y.clip(0, rows - 1)][:, x.clip(0, columns - 1)][inside]
        source, = self.interpreter.get_input_details()
        self.interpreter.set_tensor(source["index"], (pixels[None, ..., ::-1].astype(np.int16) - 128).astype(np.int8))
        self.interpreter.invoke()
        boxes, scores, prototypes, coefficients = (
            self.interpreter.get_tensor(output["index"])[0] for output in self.interpreter.get_output_details())
        boxes = (boxes * np.array([550 / self.width, 550 / self.height] * 2)).clip(0, 1)
        candidates = np.flatnonzero((scores[0] >= .2) & (scores[1:].max(0) <= scores[0]))
        selected = []
        for index in candidates[np.argsort(-scores[0, candidates], kind="stable")]:
            x1, y1, x2, y2 = boxes[index]
            if x2 <= x1 or y2 <= y1:
                continue
            if all(overlap(boxes[index], boxes[other]) <= .5 for other in selected):
                selected.append(index)
        mask_rows, mask_columns = prototypes.shape[:2]
        masks = []
        for index in selected[:8]:
            x1, y1, x2, y2 = boxes[index] * [mask_columns, mask_rows, mask_columns, mask_rows]
            region = np.s_[int(y1):int(np.ceil(y2)), int(x1):int(np.ceil(x2))]
            mask = np.zeros((mask_rows, mask_columns), bool)
            mask[region] = prototypes[region] @ coefficients[index] > 0
            masks.append(mask)
        return masks

    def in_frame(self, mask, step):
        """Sample a mask at every step-th frame pixel, as a reticle at that pixel would."""
        scale, left, top = self.place(WIDTH, HEIGHT)
        rows, columns = mask.shape
        x = ((np.arange(0, WIDTH, step) + .5) * scale + left) * columns / self.width
        y = ((np.arange(0, HEIGHT, step) + .5) * scale + top) * rows / self.height
        return mask[y.astype(int).clip(0, rows - 1)][:, x.astype(int).clip(0, columns - 1)]


def overlap(first, second):
    width = max(0, min(first[2], second[2]) - max(first[0], second[0]))
    height = max(0, min(first[3], second[3]) - max(first[1], second[1]))
    area = sum((box[2] - box[0]) * (box[3] - box[1]) for box in (first, second))
    return width * height / (area - width * height)


def scaled(array, width, height):
    return np.asarray(Image.fromarray(array).resize((width, height), Image.Resampling.LANCZOS))


def cut_out(photo, reference):
    """Cut the person out with the pinned size on a close crop, which sets the expected mask."""
    mask = reference.people(photo)[0]
    rows, columns = photo.shape[:2]
    scale, left, top = reference.place(columns, rows)
    alpha = Image.fromarray((mask * 255).astype(np.uint8)).resize((reference.width, reference.height), Image.Resampling.BILINEAR)
    alpha = np.asarray(alpha.crop((round(left), round(top), round(left + columns * scale), round(top + rows * scale)))
                       .resize((columns, rows), Image.Resampling.BILINEAR))
    y, x = np.where(alpha > 127)
    region = np.s_[y.min():y.max() + 1, x.min():x.max() + 1]
    return photo[region], alpha[region]


def neighborhood(mask, size):
    """Count true pixels in a square window around every pixel."""
    total = np.pad(np.pad(mask.astype(np.int32), size // 2).cumsum(0).cumsum(1), ((1, 0), (1, 0)))
    return total[size:, size:] - total[:-size, size:] - total[size:, :-size] + total[:-size, :-size]


def scenes():
    with Image.open(io.BytesIO(download(FULL_BODY, 44100, FULL_BODY_SHA256))) as image:
        full = np.asarray(image.convert("RGB"))
    with Image.open(io.BytesIO(download(FIXTURE, 791555, FIXTURE_SHA256))) as image:
        bust = np.asarray(image.convert("RGB"))
    reference = Profile(550, 550)
    subjects = (("full", *cut_out(full[190:660, 150:850], reference), FULL_HEIGHTS),
                ("bust", *cut_out(bust, reference), BUST_HEIGHTS))

    random = np.random.default_rng(7)
    room = np.linspace(150, 105, HEIGHT)[:, None, None] * np.array([1, .87, .72]) * np.ones((HEIGHT, WIDTH, 1))
    for _ in range(45):
        x, y = random.integers(0, WIDTH), random.integers(0, HEIGHT)
        w, h = random.integers(20, 260), random.integers(20, 220)
        room[y:y + h, x:x + w] = random.integers(20, 235, 3)
    strip = full[:, :165]
    beach = scaled(np.hstack([strip, strip[:, ::-1]] * 2), WIDTH, HEIGHT)
    backgrounds = {"room": (room, 1), "beach": (beach, 1), "dim": (room * .35, .35)}

    def noisy(frame, seed):
        return (frame + np.random.default_rng(seed).normal(0, 4, frame.shape)).clip(0, 255).astype(np.uint8)

    frames = []
    for subject, photo, alpha, heights in subjects:
        for fraction in heights:
            height = round(HEIGHT * fraction)
            width = round(photo.shape[1] * height / photo.shape[0])
            person = scaled(photo, width, height)
            cover = ((scaled(alpha, width, height) / 255 - .35) / .3).clip(0, 1)
            for background, light in backgrounds.values():
                for seed, (u, v) in enumerate(POSITIONS):
                    x, y = round(WIDTH * u - width / 2), round(HEIGHT * v - height / 2)
                    x1, y1, x2, y2 = max(0, x), max(0, y), min(WIDTH, x + width), min(HEIGHT, y + height)
                    source, target = np.s_[y1 - y:y2 - y, x1 - x:x2 - x], np.s_[y1:y2, x1:x2]
                    frame, truth = background.astype(float).copy(), np.zeros((HEIGHT, WIDTH))
                    weight = cover[source][..., None]
                    frame[target] = frame[target] * (1 - weight) + person[source] * light * weight
                    truth[target] = cover[source]
                    truth = truth > .5
                    frames.append((subject, fraction, noisy(frame, seed),
                                   (neighborhood(truth, 9) == 81)[::5, ::5], (neighborhood(truth, 25) == 0)[::5, ::5]))
    empty = [noisy(background.astype(float), 1) for background, _ in backgrounds.values()]
    return frames, [*empty, np.zeros((HEIGHT, WIDTH, 3), np.uint8)]


def evaluate(size, frames, empty):
    profile = Profile(*size)
    hits, wrong, ambiguous = {}, [], 0
    for subject, fraction, frame, body, outside in frames:
        masks = profile.people(frame)
        ambiguous += len(masks) > 1
        # A duel accepts a hit only when exactly one person is visible.
        claimed = profile.in_frame(masks[0], 5) if len(masks) == 1 else np.zeros_like(body)
        hits.setdefault((subject, fraction), []).append((claimed & body).sum() / body.sum())
        wrong.append((claimed & outside).sum() / max(1, claimed.sum()))
    false_people = sum(len(profile.people(frame)) for frame in empty)
    full = [np.mean(hits["full", fraction]) for fraction in FULL_HEIGHTS]
    bust = np.mean([np.mean(hits["bust", fraction]) for fraction in BUST_HEIGHTS])
    return full, bust, np.mean(wrong), ambiguous, false_people


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("size", nargs="+", help="Input size as WIDTHxHEIGHT")
    args = parser.parse_args()
    sizes = [tuple(map(int, size.lower().split("x"))) for size in args.size]
    started = time.monotonic()
    frames, empty = scenes()
    with ThreadPoolExecutor(8) as pool:
        results = list(pool.map(lambda size: evaluate(size, frames, empty), sizes))
    print(f"{len(frames)} frames in {time.monotonic() - started:.0f} s. Share of the visible body that registers, by")
    print("person height as a fraction of the frame height.\n")
    print("| Input | " + " | ".join(f"{fraction:.2f}" for fraction in FULL_HEIGHTS) +
          " | Bust | Off body | Ambiguous | False people |")
    print("| --- |" + " ---: |" * (len(FULL_HEIGHTS) + 4))
    for (width, height), (full, bust, wrong, ambiguous, false_people) in zip(sizes, results):
        print(f"| {width}x{height} | " + " | ".join(f"{value:.2f}" for value in full) +
              f" | {bust:.2f} | {wrong:.1%} | {ambiguous} | {false_people} |")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError) as error:
        raise SystemExit(str(error)) from error
