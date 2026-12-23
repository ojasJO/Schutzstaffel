"""Derive a smaller input size from the pinned YOLACT-Edge model without retraining.

The graph is fully convolutional and pads explicitly, so its weights and quantization do not
depend on the input size. Only tensor shapes, resize and reshape constants, and the anchor grid do.
Boxes stay pixel positions divided by 550, as in the pinned model, which keeps every quantized range valid.
Install tools/yolact-smoke-requirements.txt first.
"""

import argparse
import hashlib
import math
from pathlib import Path

import flatbuffers
import numpy as np
from ai_edge_litert import schema_py_generated as schema

SOURCE = Path(__file__).resolve().parents[1] / "vision/src/main/assets/models/yolact-edge.tflite"
SOURCE_SHA256 = "da7fa76f1b4a510581b9c7e99217f2fb751dd2c99cc540e2831d63cd02a123e4"
REFERENCE_SIDE = 550
ANCHOR_PIXELS = (24, 48, 96, 192, 384)
ANCHOR_RATIOS = (1, 1 / 2, 2)
OPERATORS = {value: name for name, value in vars(schema.BuiltinOperator).items() if name.isupper()}


def levels(length):
    """Feature-map lengths from stride 8 to stride 128. Every stride-2 step rounds up."""
    sizes = []
    for _ in range(7):
        length = (length + 1) // 2
        sizes.append(length)
    return sizes[2:]


def anchors(width, height):
    """Anchor centers and sizes as pixels divided by 550, in the graph's flattening order."""
    centers, sizes = [], []
    for columns, rows, pixels in zip(levels(width), levels(height), ANCHOR_PIXELS):
        for row in range(rows):
            for column in range(columns):
                for ratio in ANCHOR_RATIOS:
                    centers.append(((column + .5) / columns * width, (row + .5) / rows * height))
                    sizes.append((pixels * math.sqrt(ratio),) * 2)
    return np.array(centers) / REFERENCE_SIDE, np.array(sizes) / REFERENCE_SIDE


class Graph:
    def __init__(self, data):
        self.model = schema.ModelT.InitFromObj(schema.Model.GetRootAsModel(data, 0))
        self.graph, = self.model.subgraphs

    def name(self, operator):
        code = self.model.operatorCodes[operator.opcodeIndex]
        return OPERATORS[max(code.builtinCode, code.deprecatedBuiltinCode)]

    def shape(self, index):
        return [int(size) for size in self.graph.tensors[index].shape]

    def constant(self, index):
        tensor = self.graph.tensors[index]
        data = self.model.buffers[tensor.buffer].data
        if data is None or len(data) == 0:
            return None
        kind = {schema.TensorType.INT32: "<i4", schema.TensorType.INT8: "i1"}[tensor.type]
        return np.frombuffer(bytes(data), kind).reshape(self.shape(index))

    def replace(self, index, values):
        """Give the tensor its own buffer because converters share equal constants."""
        tensor = self.graph.tensors[index]
        buffer = schema.BufferT()
        buffer.data = np.frombuffer(values.tobytes(), np.uint8)
        tensor.buffer = len(self.model.buffers)
        self.model.buffers.append(buffer)
        self.resize(index, values.shape)

    def resize(self, index, shape):
        tensor = self.graph.tensors[index]
        tensor.shape = np.array(shape, np.int32)
        if tensor.shapeSignature is not None and len(tensor.shapeSignature):
            tensor.shapeSignature = tensor.shape

    def quantized(self, index, values):
        parameters = self.graph.tensors[index].quantization
        scale, = parameters.scale
        zero, = parameters.zeroPoint
        raw = np.round(values / float(scale)) + int(zero)
        # Saturating means the pinned scale cannot represent this grid.
        if raw.min() < -128 or raw.max() > 127:
            raise ValueError("The anchor grid exceeds the pinned quantized range")
        return raw.astype(np.int8)[None]

    def pack(self):
        """Keep the 16-byte buffer alignment that the TFLite schema requires."""
        def pack_buffer(buffer, builder):
            data = None if buffer.data is None else bytes(np.asarray(buffer.data, np.uint8))
            if data is not None:
                builder.StartVector(1, len(data), 16)
                builder.head -= len(data)
                builder.Bytes[builder.head:builder.head + len(data)] = data
                offset = builder.EndVector()
            schema.BufferStart(builder)
            if data is not None:
                schema.BufferAddData(builder, offset)
            return schema.BufferEnd(builder)

        original, schema.BufferT.Pack = schema.BufferT.Pack, pack_buffer
        try:
            builder = flatbuffers.Builder(1 << 24)
            builder.Finish(self.model.Pack(builder), b"TFL3")
            return bytes(builder.Output())
        finally:
            schema.BufferT.Pack = original


def window(size, kernel, stride, padding):
    if padding == schema.Padding.SAME:
        return (size + stride - 1) // stride
    return (size - kernel) // stride + 1


def resize(data, width, height):
    """Return the resized model and the number of size-dependent constants it replaced."""
    graph = Graph(data)
    tensors = graph.graph.tensors
    source, = graph.graph.inputs
    old_anchors = 3 * sum(size * size for size in levels(REFERENCE_SIDE))
    centers, sizes = anchors(width, height)
    replaced = {}

    def write(index, values):
        previous = replaced.setdefault(index, values)
        if not np.array_equal(previous, values):
            raise ValueError(f"Tensor {index} needs two different values")

    graph.resize(source, (1, height, width, 3))
    for operator in graph.graph.operators:
        name = graph.name(operator)
        options = operator.builtinOptions
        first, *rest = [int(index) for index in operator.inputs]
        shape = graph.shape(first)
        if name in ("CONV_2D", "DEPTHWISE_CONV_2D"):
            kernel = graph.shape(rest[0])
            result = [1, window(shape[1], kernel[1], options.strideH, options.padding),
                      window(shape[2], kernel[2], options.strideW, options.padding),
                      kernel[0] if name == "CONV_2D" else kernel[3]]
        elif name == "PAD":
            result = [size + int(sum(pad)) for size, pad in zip(shape, graph.constant(rest[0]))]
        elif name == "RESIZE_BILINEAR":
            # Each upsample matches the next pyramid level. The last one doubles the prototypes.
            old = int(graph.constant(rest[0])[0])
            level = {size: position for position, size in enumerate(levels(REFERENCE_SIDE))}.get(old)
            if level is None and old != 2 * levels(REFERENCE_SIDE)[0]:
                raise ValueError(f"Unexpected upsample to {old}")
            target = [2 * shape[1], 2 * shape[2]] if level is None else [levels(height)[level], levels(width)[level]]
            write(rest[0], np.array(target, np.int32))
            result = [1, *target, shape[3]]
        elif name == "RESHAPE":
            target = graph.constant(rest[0]).copy()
            fixed = 1 if target[2] == 1 else int(target[2])
            target[1] = math.prod(shape) // fixed
            write(rest[0], target)
            result = target.tolist()
        elif name == "CONCATENATION":
            result = list(shape)
            result[options.axis] = sum(graph.shape(int(index))[options.axis] for index in operator.inputs)
        elif name == "TRANSPOSE":
            result = [shape[axis] for axis in graph.constant(rest[0])]
        elif name == "STRIDED_SLICE":
            begin, end, _ = (graph.constant(index) for index in rest)
            result = [len(range(size)[slice(None if options.beginMask >> axis & 1 else int(begin[axis]),
                                            None if options.endMask >> axis & 1 else int(end[axis]))])
                      for axis, size in enumerate(shape)]
        elif name == "GATHER":
            result = shape[:options.axis] + shape[options.axis + 1:]
        elif name in ("ADD", "SUB", "MUL"):
            for index in rest:
                if graph.constant(index) is None or graph.shape(index)[1] != old_anchors:
                    continue
                write(index, graph.quantized(index, centers if name == "ADD" else sizes))
            other = replaced[rest[0]].shape if rest[0] in replaced else graph.shape(rest[0])
            result = list(np.broadcast_shapes(tuple(shape), tuple(other)))
        elif name in ("SOFTMAX", "TANH", "RELU", "EXP", "QUANTIZE", "DEQUANTIZE"):
            result = shape
        else:
            raise ValueError(f"No shape rule for {name}")
        for output in operator.outputs:
            if len(result) != len(tensors[output].shape):
                raise ValueError(f"{name} changed rank")
            graph.resize(output, result)
    for index, values in replaced.items():
        graph.replace(index, values)
    expected = [(1, len(centers), 4), (1, 80, len(centers)),
                (1, 2 * levels(height)[0], 2 * levels(width)[0], 32), (1, len(centers), 32)]
    if [tuple(graph.shape(index)) for index in graph.graph.outputs] != expected:
        raise ValueError("Resized outputs do not match the decoder contract")
    return graph, replaced


def check_reference(data):
    """Rebuilding the pinned size must reproduce every shape and size-dependent constant."""
    before = Graph(data)
    after, replaced = resize(data, REFERENCE_SIDE, REFERENCE_SIDE)
    for index in range(len(before.graph.tensors)):
        if before.shape(index) != after.shape(index):
            raise ValueError(f"Tensor {index} shape differs at the reference size")
    worst = 0
    for index in replaced:
        difference = np.abs(before.constant(index).astype(int) - after.constant(index).astype(int)).max()
        worst = max(worst, int(difference))
    return len(replaced), worst


def pinned_model():
    data = SOURCE.read_bytes()
    if hashlib.sha256(data).hexdigest() != SOURCE_SHA256:
        raise ValueError("The pinned model is missing or changed. Run tools/import_yolact.py --fetch.")
    return data


def derive(width, height):
    """Check the rules against the pinned size, then return the model at the requested size."""
    data = pinned_model()
    if check_reference(data)[1]:
        raise ValueError("The rebuild does not reproduce the pinned model")
    return resize(data, width, height)[0].pack()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("size", nargs="*", help="Input size as WIDTHxHEIGHT, such as 358x166")
    parser.add_argument("--output", type=Path, default=Path("build/vision-profiles"))
    args = parser.parse_args()
    count, worst = check_reference(pinned_model())
    print(f"Reference check: {count} constants rebuilt, largest difference {worst}")
    args.output.mkdir(parents=True, exist_ok=True)
    for size in args.size:
        width, height = map(int, size.lower().split("x"))
        model = derive(width, height)
        path = args.output / f"yolact-edge-{width}x{height}.tflite"
        path.write_bytes(model)
        print(f"{path} {len(model)} bytes SHA-256 {hashlib.sha256(model).hexdigest()}")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError) as error:
        raise SystemExit(str(error)) from error
