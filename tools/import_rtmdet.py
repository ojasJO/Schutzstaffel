"""Verify or rebuild the person model, and hold the desktop reference for its decoder.

Without arguments the script checks the bundled files. The other options need tools/rtmdet-requirements.txt.
"""

import argparse
from collections import OrderedDict
import hashlib
import io
from pathlib import Path
import pickle
import struct
import subprocess
from tempfile import TemporaryDirectory
import types
from urllib.request import urlopen

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "vision/src/main/assets/models"
GRAPH = "rtmdet-ins-tiny.ncnn.param"
WEIGHTS = "rtmdet-ins-tiny.ncnn.bin"
MANIFEST = "rtmdet-ins-tiny.properties"
NOTICES = (
    ("https://raw.githubusercontent.com/open-mmlab/mmdetection/v3.3.0/LICENSE", "RTMDET-LICENSE.txt", 11398,
     "874b8b2e6f12306a1ff7812c068a0dbf880418b8ac1f7190382bd6c6da9f23a1"),
    ("https://raw.githubusercontent.com/Tencent/ncnn/20261020/LICENSE.txt", "NCNN-LICENSE.txt", 6427, "7c974bac98848df46be1af5bdaa3c3c9c01f6082a90f55caeb7f60c6208aa255"),
)
MEAN, SCALE = (103.53, 116.28, 123.675), (1 / 57.375, 1 / 57.12, 1 / 58.395)
CHECKPOINT_BYTES = 22_757_492
FIXTURE = (
    "https://raw.githubusercontent.com/scikit-image/scikit-image/"
    "v0.24.0/skimage/data/astronaut.png"
)
FIXTURE_SHA256 = "88431cd9653ccd539741b555fb0a46b61558b301d4110412b5bc28b5e3ea6cb5"
EXPECTED = ROOT / "vision/src/test/resources/two-people.bin"

WIDTH, HEIGHT = 512, 224
STRIDES = (8, 16, 32)
CELL = 2
MINIMUM_SCORE, MAXIMUM_BOX_OVERLAP, MAXIMUM_MASK_OVERLAP = 0.3, 0.6, 0.6
MAXIMUM_PEOPLE, MINIMUM_CELLS, MARGIN = 16, 12, 8


def validate(data, size, digest, name):
    if len(data) != size or hashlib.sha256(data).hexdigest() != digest:
        raise ValueError(f"Size or SHA-256 mismatch for {name}")


def download(url, size, digest):
    with urlopen(url, timeout=60) as response:
        data = response.read(size + 1)
    validate(data, size, digest, url)
    return data


def manifest():
    return dict(line.split("=", 1) for line in (ASSETS / MANIFEST).read_text(encoding="utf-8").splitlines()
                if line and not line.startswith("#"))


def read_checkpoint(data):
    """Read the weights without running code from the file. Everything but tensors becomes an empty stand-in."""
    import torch

    class Ignored:
        def __new__(cls, *args, **kwargs):
            return object.__new__(cls)

        def __init__(self, *args, **kwargs):
            pass

        def __setstate__(self, state):
            pass

        def __call__(self, *args, **kwargs):
            return self

        def append(self, item):
            pass

        def extend(self, items):
            pass

        def __setitem__(self, key, item):
            pass

    class Tensors(pickle.Unpickler):
        def find_class(self, module, name):
            if (module, name) == ("collections", "OrderedDict"):
                return OrderedDict
            if module == "torch._utils" and name in ("_rebuild_tensor_v2", "_rebuild_parameter"):
                return getattr(torch._utils, name)
            if module == "torch" and name.endswith("Storage") and hasattr(torch, name):
                return getattr(torch, name)
            return Ignored

    reader = types.SimpleNamespace(
        Unpickler=Tensors, load=lambda file, **options: Tensors(file, **options).load(),
        UnpicklingError=pickle.UnpicklingError, __name__="tensors")
    return torch.load(io.BytesIO(data), map_location="cpu", pickle_module=reader, weights_only=False)["state_dict"]


def build_network(state):
    """RTMDet-Ins tiny for the person class only. The names follow mmdetection v3.3.0, so every weight must fit."""
    import torch
    from torch import nn
    from torch.nn import functional as F

    class Conv(nn.Module):
        def __init__(self, inputs, outputs, size=1, stride=1, groups=1):
            super().__init__()
            self.conv = nn.Conv2d(inputs, outputs, size, stride, size // 2, groups=groups, bias=False)
            self.bn = nn.BatchNorm2d(outputs)

        def forward(self, x):
            return F.silu(self.bn(self.conv(x)))

    class Separable(nn.Module):
        def __init__(self, channels, size):
            super().__init__()
            self.depthwise_conv = Conv(channels, channels, size, groups=channels)
            self.pointwise_conv = Conv(channels, channels)

        def forward(self, x):
            return self.pointwise_conv(self.depthwise_conv(x))

    class Block(nn.Module):
        def __init__(self, channels, residual):
            super().__init__()
            self.conv1, self.conv2, self.residual = Conv(channels, channels, 3), Separable(channels, 5), residual

        def forward(self, x):
            y = self.conv2(self.conv1(x))
            return x + y if self.residual else y

    class Attention(nn.Module):
        def __init__(self, channels):
            super().__init__()
            self.fc = nn.Conv2d(channels, channels, 1)

        def forward(self, x):
            return x * F.hardsigmoid(self.fc(x.mean((2, 3), keepdim=True)))

    class Stage(nn.Module):
        def __init__(self, inputs, outputs, backbone):
            super().__init__()
            half = outputs // 2
            self.main_conv, self.short_conv, self.final_conv = Conv(inputs, half), Conv(inputs, half), Conv(2 * half, outputs)
            self.blocks = nn.Sequential(Block(half, backbone and outputs < 384))
            self.attention = Attention(2 * half) if backbone else nn.Identity()

        def forward(self, x):
            return self.final_conv(self.attention(torch.cat((self.blocks(self.main_conv(x)), self.short_conv(x)), 1)))

    class Pooling(nn.Module):
        def __init__(self, channels):
            super().__init__()
            self.conv1, self.conv2 = Conv(channels, channels // 2), Conv(channels * 2, channels)

        def forward(self, x):
            x = self.conv1(x)
            return self.conv2(torch.cat([x] + [F.max_pool2d(x, size, 1, size // 2) for size in (5, 9, 13)], 1))

    class Backbone(nn.Module):
        def __init__(self):
            super().__init__()
            self.stem = nn.Sequential(Conv(3, 12, 3, 2), Conv(12, 12, 3), Conv(12, 24, 3))
            for number, channels in enumerate((48, 96, 192, 384), 1):
                pooling = [Pooling(channels)] if number == 4 else []
                setattr(self, f"stage{number}", nn.Sequential(
                    Conv(channels // 2, channels, 3, 2), *pooling, Stage(channels, channels, True)))

        def forward(self, x):
            low = self.stage2(self.stage1(self.stem(x)))
            middle = self.stage3(low)
            return low, middle, self.stage4(middle)

    class Neck(nn.Module):
        def __init__(self):
            super().__init__()
            self.reduce_layers = nn.ModuleList([Conv(384, 192), Conv(192, 96)])
            self.top_down_blocks = nn.ModuleList([Stage(384, 192, False), Stage(192, 96, False)])
            self.downsamples = nn.ModuleList([Conv(96, 96, 3, 2), Conv(192, 192, 3, 2)])
            self.bottom_up_blocks = nn.ModuleList([Stage(192, 192, False), Stage(384, 384, False)])
            self.out_convs = nn.ModuleList([Conv(channels, 96, 3) for channels in (96, 192, 384)])

        def forward(self, levels):
            low, middle, high = levels
            high = self.reduce_layers[0](high)
            middle = self.reduce_layers[1](self.top_down_blocks[0](torch.cat((F.interpolate(high, scale_factor=2.), middle), 1)))
            low = self.top_down_blocks[1](torch.cat((F.interpolate(middle, scale_factor=2.), low), 1))
            middle = self.bottom_up_blocks[0](torch.cat((self.downsamples[0](low), middle), 1))
            high = self.bottom_up_blocks[1](torch.cat((self.downsamples[1](middle), high), 1))
            return [conv(value) for conv, value in zip(self.out_convs, (low, middle, high))]

    class MaskHead(nn.Module):
        def __init__(self):
            super().__init__()
            self.fusion_conv, self.projection = nn.Conv2d(288, 96, 1), nn.Conv2d(96, 8, 1)
            self.stacked_convs = nn.Sequential(*[Conv(96, 96, 3) for _ in range(4)])

        def forward(self, levels):
            size = levels[0].shape[-2:]
            larger = [F.interpolate(value, size=size, mode="bilinear", align_corners=False) for value in levels[1:]]
            return self.projection(self.stacked_convs(self.fusion_conv(torch.cat([levels[0], *larger], 1))))

    class Head(nn.Module):
        def __init__(self):
            super().__init__()
            for kind, channels in (("cls", 1), ("reg", 4), ("kernel", 169)):
                setattr(self, f"{kind}_convs", nn.ModuleList(
                    [nn.Sequential(Conv(96, 96, 3), Conv(96, 96, 3)) for _ in STRIDES]))
                setattr(self, f"rtm_{kind}", nn.ModuleList([nn.Conv2d(96, channels, 1) for _ in STRIDES]))
            self.mask_head = MaskHead()

        def forward(self, levels):
            def rows(kind):
                return torch.cat([
                    last(convs(value)).flatten(2).transpose(1, 2) for convs, last, value in
                    zip(getattr(self, f"{kind}_convs"), getattr(self, f"rtm_{kind}"), levels)], 1)

            return rows("cls"), rows("reg").relu(), rows("kernel"), self.mask_head(levels).permute(0, 2, 3, 1)

    class Network(nn.Module):
        def __init__(self):
            super().__init__()
            self.backbone, self.neck, self.bbox_head = Backbone(), Neck(), Head()

        def forward(self, x):
            return self.bbox_head(self.neck(self.backbone(x)))

    network = Network()
    # COCO class 0 is person, so the other class filters are left out.
    network.load_state_dict({name: value[:1] if ".rtm_cls." in name else value for name, value in state.items()
                             if not name.startswith("data_preprocessor")}, strict=True)
    return network.eval()


def convert(network, folder):
    """An NCNN graph with half-precision weights."""
    import pnnx
    import torch

    torch.onnx.export(network, torch.zeros(1, 3, HEIGHT, WIDTH), folder / "model.onnx", opset_version=13, dynamo=False)
    subprocess.run([pnnx.EXEC_PATH, "model.onnx", f"inputshape=[1,3,{HEIGHT},{WIDTH}]", "fp16=1"],
                   cwd=folder, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return (folder / "model.ncnn.param").read_bytes().replace(b"\r\n", b"\n"), (folder / "model.ncnn.bin").read_bytes()


def enlarge_bilinear(values, height, width, ratio):
    import numpy as np

    y = np.clip((np.arange(height) + .5) / ratio - .5, 0, values.shape[0] - 1)
    x = np.clip((np.arange(width) + .5) / ratio - .5, 0, values.shape[1] - 1)
    top, left = y.astype(int), x.astype(int)
    bottom, right = np.minimum(top + 1, values.shape[0] - 1), np.minimum(left + 1, values.shape[1] - 1)
    down, along = (y - top)[:, None], (x - left)[None]
    return ((values[top][:, left] * (1 - along) + values[top][:, right] * along) * (1 - down)
            + (values[bottom][:, left] * (1 - along) + values[bottom][:, right] * along) * down)


def decode(scores, reach, kernels, features, width=WIDTH, height=HEIGHT):
    """One (score, mask) for each person. PersonDecoder.kt does the same on the phone."""
    import numpy as np

    places = np.concatenate([
        np.stack([*np.meshgrid(np.arange(width // stride) * stride, np.arange(height // stride) * stride),
                  np.full((height // stride, width // stride), stride)], -1).reshape(-1, 3)
        for stride in STRIDES]).astype(np.float32)
    chance = 1 / (1 + np.exp(-scores[:, 0]))
    candidates = []
    for index in np.where(chance >= MINIMUM_SCORE)[0]:
        x, y, stride = places[index]
        left, top, right, bottom = reach[index] * stride
        if right + left > 0 and bottom + top > 0:
            candidates.append((chance[index], index, (x - left, y - top, x + right, y + bottom)))
    candidates.sort(key=lambda item: -item[0])

    def overlap(a, b):
        common = max(0, min(a[2], b[2]) - max(a[0], b[0])) * max(0, min(a[3], b[3]) - max(a[1], b[1]))
        return common / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - common)

    kept = []
    for candidate in candidates:
        if all(overlap(candidate[2], other[2]) <= MAXIMUM_BOX_OVERLAP for other in kept):
            kept.append(candidate)
        if len(kept) == MAXIMUM_PEOPLE:
            break
    rows, columns = features.shape[:2]
    grid_x, grid_y = np.meshgrid(np.arange(columns) * 8., np.arange(rows) * 8.)
    mask_height, mask_width = height // CELL, width // CELL
    drawn = []
    for score, index, box in kept:
        x, y, stride = places[index]
        kernel = kernels[index]
        value = np.concatenate([((x - grid_x) / (stride * 8))[..., None], ((y - grid_y) / (stride * 8))[..., None],
                                features], -1).astype(np.float32)
        value = np.maximum(value @ kernel[:80].reshape(8, 10).T + kernel[152:160], 0)
        value = np.maximum(value @ kernel[80:144].reshape(8, 8).T + kernel[160:168], 0)
        logits = enlarge_bilinear((value @ kernel[144:152] + kernel[168]), mask_height, mask_width, 8 // CELL)
        plane = np.full_like(logits, -1.)
        left, top = max(0, int((box[0] - MARGIN) // CELL)), max(0, int((box[1] - MARGIN) // CELL))
        right = min(mask_width, int(np.ceil((box[2] + MARGIN) / CELL)))
        bottom = min(mask_height, int(np.ceil((box[3] + MARGIN) / CELL)))
        plane[top:bottom, left:right] = logits[top:bottom, left:right]
        size = (plane > 0).sum()
        if size < MINIMUM_CELLS or any(
                ((plane > 0) & (other > 0)).sum() > MAXIMUM_MASK_OVERLAP * min(size, (other > 0).sum())
                for _, other in drawn):
            continue
        drawn.append((float(score), plane))
    if not drawn:
        return []
    stack = np.stack([plane for _, plane in drawn])
    owner = np.where(stack.max(0) > 0, stack.argmax(0), -1)
    return [(score, owner == index) for index, (score, _) in enumerate(drawn) if (owner == index).sum() >= MINIMUM_CELLS]


def two_people():
    """The pinned public-domain portrait twice. The second copy stands in front and hides a part of the first."""
    from PIL import Image

    with Image.open(io.BytesIO(download(FIXTURE, 791555, FIXTURE_SHA256))) as source:
        person = source.convert("RGB").resize((HEIGHT, HEIGHT), Image.Resampling.BILINEAR)
    image = Image.new("RGB", (WIDTH, HEIGHT), (114, 114, 114))
    image.paste(person, (100, 0))
    image.paste(person.crop((20, 0, HEIGHT, HEIGHT)), (210, 0))
    return image


def infer(image):
    import ncnn
    import numpy as np

    with ncnn.Net() as network:
        network.opt.use_vulkan_compute = False
        if network.load_param(str(ASSETS / GRAPH)) or network.load_model(str(ASSETS / WEIGHTS)):
            raise ValueError("NCNN cannot read the model")
        pixels = np.ascontiguousarray(np.asarray(image)[..., ::-1])
        source = ncnn.Mat.from_pixels(pixels, ncnn.Mat.PixelType.PIXEL_BGR, WIDTH, HEIGHT)
        source.substract_mean_normalize(MEAN, SCALE)
        with network.create_extractor() as extractor:
            extractor.input("in0", source)
            outputs = [np.array(extractor.extract(f"out{index}")[1]).copy() for index in range(4)]
    if ";".join(",".join(map(str, output.shape)) for output in outputs) != manifest()["output_shapes"]:
        raise ValueError("The model outputs do not match the manifest")
    return outputs


def pack_expected(outputs, people):
    """The outputs that matter for the picture and the masks that the reference draws from them."""
    import numpy as np

    scores, reach, kernels, features = outputs
    logit = np.log(MINIMUM_SCORE / (1 - MINIMUM_SCORE))
    places = np.where(scores[:, 0] >= logit)[0]
    data = struct.pack("<ii", len(places), len(people))
    for place in places:
        data += struct.pack("<i", place) + np.concatenate([scores[place], reach[place], kernels[place]]).astype("<f4").tobytes()
    data += features.astype("<f4").tobytes()
    for score, mask in people:
        data += struct.pack("<f", score) + np.packbits(mask).tobytes()
    return data


def smoke_test(write):
    from PIL import Image

    blank = decode(*infer(Image.new("RGB", (WIDTH, HEIGHT))))
    outputs = infer(two_people())
    people = decode(*outputs)
    if blank or len(people) != 2:
        raise ValueError(f"Expected 0 and 2 people, found {len(blank)} and {len(people)}")
    front, back = sorted(people, key=lambda person: -person[1].sum())
    # The shoulder of the person in front covers this cell of the person behind.
    if not front[1][80, 140] or back[1][80, 140] or not back[1][60, 100] or (front[1] & back[1]).any():
        raise ValueError("The masks do not separate the person in front from the person behind")
    if write:
        EXPECTED.parent.mkdir(parents=True, exist_ok=True)
        EXPECTED.write_bytes(pack_expected(outputs, people))
    print("Desktop check passed:", ", ".join(f"person {score:.3f} with {mask.sum()} cells" for score, mask in people))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rebuild", action="store_true", help="Download the published weights and convert them again")
    parser.add_argument("--smoke-test", action="store_true", help="Run the model on a picture of two overlapping people")
    parser.add_argument("--write-expected", action="store_true", help="Also save the result for the Android unit test")
    args = parser.parse_args()
    facts = manifest()
    pinned = [(GRAPH, int(facts["graph_bytes"]), facts["graph_sha256"]),
              (WEIGHTS, int(facts["weights_bytes"]), facts["weights_sha256"])]
    if args.rebuild:
        source = download(facts["source"], CHECKPOINT_BYTES, facts["source_sha256"])
        with TemporaryDirectory(dir=ROOT / "tools", ignore_cleanup_errors=True) as folder:
            converted = convert(build_network(read_checkpoint(source)), Path(folder))
        for (name, size, digest), data in zip(pinned, converted):
            validate(data, size, digest, f"the converted {name}")
            (ASSETS / name).write_bytes(data)
    for name, size, digest in pinned:
        validate((ASSETS / name).read_bytes(), size, digest, name)
        print(f"Verified {name} ({size} bytes, SHA-256 {digest})")
    for _, name, size, digest in NOTICES:
        validate((ASSETS / name).read_bytes().replace(b"\r\n", b"\n"), size, digest, name)
        print(f"Verified {name}")
    if args.smoke_test or args.write_expected:
        smoke_test(args.write_expected)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError) as error:
        raise SystemExit(str(error)) from error
