"""Small glTF reader and writer, and the texture work shared by import_guns.py and make_skins.py."""
import io
import json
import math
import struct

import numpy as np
from PIL import Image

KINDS = {5120: 'b', 5121: 'B', 5122: '<h', 5123: '<u2', 5125: '<u4', 5126: '<f4'}
WIDTHS = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'MAT4': 16}


def matrix(q):
    x, y, z, w = q
    return np.array([[1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
                     [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
                     [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)]])


def multiply(a, b):
    ax, ay, az, aw = a
    bx, by, bz, bw = b
    return np.array([aw * bx + ax * bw + ay * bz - az * by, aw * by - ax * bz + ay * bw + az * bx,
                     aw * bz + ax * by - ay * bx + az * bw, aw * bw - ax * bx - ay * by - az * bz])


def turn(yaw=0, pitch=0, roll=0):
    """Quaternion for degrees around y, then x, then z."""
    half = [math.radians(v) / 2 for v in (yaw, pitch, roll)]
    y, p, r = [(math.sin(h), math.cos(h)) for h in half]
    return multiply(multiply((0, y[0], 0, y[1]), (p[0], 0, 0, p[1])), (0, 0, r[0], r[1]))


class Model:
    """Reads a GLB as named parts of triangles in the space of the whole model."""

    def __init__(self, path):
        raw = path.read_bytes()
        size = struct.unpack('<I', raw[12:16])[0]
        self.doc, self.data = json.loads(raw[20:20 + size]), raw[28 + size:]
        self.world = {}
        for root in self.doc['scenes'][self.doc.get('scene', 0)]['nodes']:
            self._place(root, np.eye(4))
        names = [n.get('name', '') for n in self.doc['nodes']]
        self.index = {name: i for i, name in enumerate(names)}

    def _place(self, i, parent):
        node, m = self.doc['nodes'][i], np.eye(4)
        if 'matrix' in node:
            m = np.array(node['matrix'], float).reshape(4, 4).T
        else:
            m[:3, :3] = matrix(node.get('rotation', (0, 0, 0, 1))) * np.array(node.get('scale', (1, 1, 1)))
            m[:3, 3] = node.get('translation', (0, 0, 0))
        self.world[i] = parent @ m
        for child in node.get('children', []):
            self._place(child, self.world[i])

    def read(self, i):
        a = self.doc['accessors'][i]
        v = self.doc['bufferViews'][a['bufferView']]
        kind, width = np.dtype(KINDS[a['componentType']]), WIDTHS[a['type']]
        start = v.get('byteOffset', 0) + a.get('byteOffset', 0)
        step = v.get('byteStride') or kind.itemsize * width
        array = np.ndarray((a['count'], width), kind, self.data, start, (step, kind.itemsize)).copy()
        return array / np.iinfo(kind).max if a.get('normalized') else array

    def primitives(self, name):
        """(positions, normals, texture coordinates or None, indices, material number) of one node."""
        i = self.index[name]
        node, m = self.doc['nodes'][i], self.world[i]
        flip = np.linalg.det(m[:3, :3]) < 0
        for p in self.doc['meshes'][node['mesh']]['primitives']:
            at = p['attributes']
            position = self.read(at['POSITION']) @ m[:3, :3].T + m[:3, 3]
            normal = self.read(at['NORMAL']) @ np.linalg.inv(m[:3, :3])
            normal /= np.linalg.norm(normal, axis=1, keepdims=True) + 1e-12
            uv = self.read(at['TEXCOORD_0']) if 'TEXCOORD_0' in at else None
            index = self.read(p['indices']) if 'indices' in p else np.arange(len(position))
            index = index.reshape(-1, 3).astype('i8')
            yield position, normal, uv, index[:, ::-1] if flip else index, p.get('material', 0)

    def point(self, name):
        return self.world[self.index[name]][:3, 3]

    def image(self, texture):
        source = self.doc['images'][self.doc['textures'][texture['index']]['source']]
        v = self.doc['bufferViews'][source['bufferView']]
        start = v.get('byteOffset', 0)
        return Image.open(io.BytesIO(self.data[start:start + v['byteLength']])).convert('RGB')


def linear(c):
    return np.where(c <= .04045, c / 12.92, ((c + .055) / 1.055) ** 2.4)


def srgb(c):
    c = np.clip(c, 0, 1)
    return np.where(c <= .0031308, c * 12.92, 1.055 * c ** (1 / 2.4) - .055)


def pixels(image, size):
    return np.asarray(image.resize((size, size), Image.LANCZOS), 'f8') / 255


def jpeg(array, quality=88):
    out = io.BytesIO()
    Image.fromarray((np.clip(array, 0, 1) * 255 + .5).astype('u1')).save(out, 'JPEG', quality=quality,
                                                                       subsampling=0, optimize=True)
    return out.getvalue()


def sheet(model, cells):
    """
    Combines a gun's textures. cells: (material numbers, size) from left to right, one square each.
    Returns colour, normal and (occlusion, roughness, metal) arrays and each material's place in the sheet.
    """
    width, height = sum(size for _, size in cells), max(size for _, size in cells)
    color, normal, surface = np.zeros((height, width, 3)), np.zeros((height, width, 3)), np.zeros((height, width, 3))
    place, x = {}, 0
    for numbers, size in cells:
        material = model.doc['materials'][numbers[0]]
        base = material.get('pbrMetallicRoughness', {})
        box = slice(0, size), slice(x, x + size)
        tint = np.array(base.get('baseColorFactor', (1, 1, 1, 1))[:3])
        color[box] = srgb(linear(pixels(model.image(base['baseColorTexture']), size)) * tint)
        normal[box] = pixels(model.image(material['normalTexture']), size)
        packed = pixels(model.image(base['metallicRoughnessTexture']), size)
        if 'occlusionTexture' not in material:
            packed[..., 0] = 1
        packed[..., 1] *= base.get('roughnessFactor', 1)
        packed[..., 2] *= base.get('metallicFactor', 1)
        surface[box] = packed
        for n in numbers:
            place[n] = (x / width, size / width, size / height)
        x += size
    vector = normal * 2 - 1
    normal = vector / (np.linalg.norm(vector, axis=2, keepdims=True) + 1e-9) / 2 + .5
    return color, normal, surface, place


class Writer:
    def __init__(self):
        self.data, self.doc = bytearray(), dict(
            asset=dict(version='2.0'), scene=0, nodes=[], meshes=[], materials=[], textures=[], images=[],
            samplers=[dict(magFilter=9729, minFilter=9987, wrapS=33071, wrapT=33071)],
            accessors=[], bufferViews=[], animations=[])

    def view(self, raw):
        self.data.extend(b'\0' * (-len(self.data) % 4))
        self.doc['bufferViews'].append(dict(buffer=0, byteOffset=len(self.data), byteLength=len(raw)))
        self.data.extend(raw)
        return len(self.doc['bufferViews']) - 1

    def array(self, values, kind, shape, bounds=False, normalized=False):
        a = np.asarray(values, kind)
        entry = dict(bufferView=self.view(a.tobytes()), count=len(a), type=shape,
                     componentType={'<f4': 5126, '<u2': 5123, '<u4': 5125}[kind])
        if normalized:
            entry['normalized'] = True
        if bounds:
            flat = a.reshape(len(a), -1)
            entry.update(min=flat.min(0).tolist(), max=flat.max(0).tolist())
        self.doc['accessors'].append(entry)
        return len(self.doc['accessors']) - 1

    def texture(self, raw):
        self.doc['images'].append(dict(bufferView=self.view(raw), mimeType='image/jpeg'))
        self.doc['textures'].append(dict(source=len(self.doc['images']) - 1, sampler=0))
        return dict(index=len(self.doc['textures']) - 1)

    def material(self, **fields):
        if fields not in self.doc['materials']:
            self.doc['materials'].append(fields)
        return self.doc['materials'].index(fields)

    def mesh(self, pieces):
        """pieces: (positions, normals, texture coordinates or None, indices, material). Same materials are joined."""
        joined = {}
        for piece in pieces:
            joined.setdefault((piece[4], piece[2] is not None), []).append(piece)
        primitives = []
        for (material, textured), group in joined.items():
            count = np.cumsum([0] + [len(g[0]) for g in group])
            vertex = np.concatenate([np.c_[g[0].round(5), (g[1] * 100).round() / 100] for g in group])
            if textured:
                vertex = np.c_[vertex, (np.concatenate([g[2] for g in group]).clip(0, 1) * 65535).round()]
            index = np.concatenate([g[3] + start for g, start in zip(group, count)])
            vertex, back = np.unique(vertex, axis=0, return_inverse=True)
            index = back.reshape(-1)[index]
            index = index[(index[:, 0] != index[:, 1]) & (index[:, 1] != index[:, 2]) & (index[:, 0] != index[:, 2])]
            at = dict(POSITION=self.array(vertex[:, :3], '<f4', 'VEC3', bounds=True),
                      NORMAL=self.array(vertex[:, 3:6], '<f4', 'VEC3'))
            if textured:
                at['TEXCOORD_0'] = self.array(vertex[:, 6:], '<u2', 'VEC2', normalized=True)
            primitives.append(dict(material=material, attributes=at,
                                   indices=self.array(index.reshape(-1), '<u2' if len(vertex) < 65536 else '<u4', 'SCALAR')))
        self.doc['meshes'].append(dict(primitives=primitives))
        return len(self.doc['meshes']) - 1

    def node(self, **fields):
        self.doc['nodes'].append(fields)
        return len(self.doc['nodes']) - 1

    def clip(self, name, times, tracks):
        """tracks: (node, path, one value for each time)."""
        shared = self.array(times, '<f4', 'SCALAR', bounds=True)
        samplers = [dict(input=shared, output=self.array(np.round(values, 6), '<f4',
                                                         'VEC4' if path == 'rotation' else 'VEC3'))
                    for _, path, values in tracks]
        channels = [dict(sampler=i, target=dict(node=node, path=path)) for i, (node, path, _) in enumerate(tracks)]
        self.doc['animations'].append(dict(name=name, samplers=samplers, channels=channels))

    def save(self, path, root, credit):
        doc = {k: v for k, v in self.doc.items() if v != []}
        doc['asset'].update(generator='import_guns.py', copyright=credit)
        doc['scenes'] = [dict(nodes=[root])]
        doc['buffers'] = [dict(byteLength=len(self.data) + -len(self.data) % 4)]
        head = json.dumps(doc, separators=(',', ':'), ensure_ascii=False).encode()
        head += b' ' * (-len(head) % 4)
        body = bytes(self.data) + b'\0' * (-len(self.data) % 4)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(struct.pack('<4sIIII', b'glTF', 2, 28 + len(head) + len(body), len(head), 0x4E4F534A) + head +
                         struct.pack('<II', len(body), 0x004E4942) + body)
