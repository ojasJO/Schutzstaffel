"""Assemble the range GLBs from the extracted Quaternius OBJ and glTF packs."""
import argparse
from io import BytesIO
import json
import math
from functools import cache
from pathlib import Path
import struct

from PIL import Image


ASSETS = Path(__file__).resolve().parents[1] / 'src/main/assets'
UNLIT = 'KHR_materials_unlit'


def save_glb(path, document, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    document['buffers'] = [{'byteLength': len(data)}]
    header = json.dumps(document, separators=(',', ':')).encode()
    header += b' ' * (-len(header) % 4)
    data += b'\0' * (-len(data) % 4)
    path.write_bytes(struct.pack('<4sII', b'glTF', 2, 28 + len(header) + len(data)) +
                     struct.pack('<I4s', len(header), b'JSON') + header +
                     struct.pack('<I4s', len(data), b'BIN\0') + data)


@cache
def model(path):
    vertices, triangles, colors = [], [], {}
    paint = (0.2, 0.2, 0.2)
    for line in path.read_text().splitlines():
        fields = line.split()
        if not fields:
            continue
        kind, *values = fields
        if kind == 'mtllib':
            for row in path.with_name(' '.join(values)).read_text().splitlines():
                words = row.split()
                if words and words[0] == 'newmtl':
                    material = ' '.join(words[1:])
                if words and words[0] == 'Kd':
                    colors[material] = tuple(map(float, words[1:4]))
        elif kind == 'usemtl':
            paint = colors.get(' '.join(values), (0.2, 0.2, 0.2))
        elif kind == 'v':
            vertices.append(tuple(map(float, values[:3])))
        elif kind == 'f':
            face = [int(token.split('/')[0]) for token in values]
            face = [vertices[i - 1 if i > 0 else i] for i in face]
            triangles.extend((face[0], face[i], face[i + 1], paint) for i in range(1, len(face) - 1))
    return triangles


def room(source):
    positions, colors, indices, vertex_ids = [], [], [], {}

    def add(part, x, y, z, turn=0, stretch_x=1, flip=False):
        c, s = math.cos(math.radians(turn)), math.sin(math.radians(turn))
        for a, b, d, paint in model(source / f'{part}.obj'):
            points = [(x + vx * stretch_x * c + vz * s, y + vy * (-1 if flip else 1),
                       z + vz * c - vx * stretch_x * s) for vx, vy, vz in (a, b, d)]
            a, b, d = points
            u, v = [b[i]-a[i] for i in range(3)], [d[i]-a[i] for i in range(3)]
            normal = (u[1]*v[2]-u[2]*v[1], u[2]*v[0]-u[0]*v[2], u[0]*v[1]-u[1]*v[0])
            length = math.hypot(*normal)
            if length < 1e-9:
                continue
            light = 0.40 + abs(normal[1]) / length * 0.27 + abs(normal[2]) / length * 0.12
            tint = (0.86, 0.95, 1.0)
            color = tuple(min(1, component * light * t) for component, t in zip(paint, tint))
            for point in points:
                key = (point, color)
                if key not in vertex_ids:
                    vertex_ids[key] = len(vertex_ids)
                    positions.extend(point)
                    colors.extend(color)
                indices.append(vertex_ids[key])

    for z in range(1, -12, -2):
        for x in (-2, 2):
            add('FloorTile_Basic', x, -1.45, z, stretch_x=2)
            add('RoofTile_Details' if z in (-1, -5, -9) else 'RoofTile_Plate', x, 2.65, z,
                stretch_x=2, flip=True)
    for z in (0, -4, -8, -12):
        add('Wall_1', -4, -1.45, z, 90)
        add('Wall_1', 4, -1.45, z, -90)
    for x in (-2, 2):
        add('Wall_2', x, -1.45, -11.8)
        add('Column_1', x * 1.55, -1.45, -9.5)

    data, views, accessors = bytearray(), [], []
    for values, fmt, code, width, target in ((positions, 'f', 5126, 3, 34962),
                                             (colors, 'f', 5126, 3, 34962),
                                             (indices, 'I', 5125, 1, 34963)):
        offset = len(data)
        data.extend(struct.pack(f'<{len(values)}{fmt}', *values))
        views.append(dict(buffer=0, byteOffset=offset, byteLength=len(data)-offset, target=target))
        accessors.append(dict(bufferView=len(views)-1, componentType=code,
                              count=len(values)//width, type='VEC3' if width == 3 else 'SCALAR'))
    accessors[0].update(min=[min(positions[i::3]) for i in range(3)],
                        max=[max(positions[i::3]) for i in range(3)])
    document = dict(asset=dict(version='2.0'), extensionsUsed=[UNLIT], scene=0,
                    scenes=[dict(nodes=[0])], nodes=[dict(mesh=0)], bufferViews=views, accessors=accessors,
                    materials=[dict(doubleSided=True, extensions={UNLIT: {}})],
                    meshes=[dict(primitives=[dict(attributes=dict(POSITION=0, COLOR_0=1),
                                                  indices=2, material=0)])])
    path = ASSETS / 'environments' / 'training_bay.glb'
    save_glb(path, document, data)
    print(f'{path.name}: {len(indices)//3} triangles, {path.stat().st_size:,} bytes')


def target(source):
    document = json.loads((source / 'Enemy_EyeDrone.gltf').read_text())
    data = bytearray((source / document['buffers'][0]['uri']).read_bytes())
    document['animations'] = [clip for clip in document['animations'] if clip['name'] in ('Idle', 'Hit')]
    data.extend(b'\0' * (-len(data) % 4))
    image = document['images'][1]
    with Image.open(source / image.pop('uri')) as texture:
        texture.thumbnail((1024, 1024), Image.Resampling.LANCZOS)
        packed = BytesIO()
        texture.save(packed, format='PNG', optimize=True)
        pixels = packed.getvalue()
    image['bufferView'] = len(document['bufferViews'])
    document['bufferViews'].append(dict(buffer=0, byteOffset=len(data), byteLength=len(pixels)))
    data.extend(pixels)
    document['images'] = [image]
    document['textures'] = [dict(sampler=0, source=0)]
    document['materials'] = [dict(doubleSided=True, extensions={UNLIT: {}},
                                  pbrMetallicRoughness=dict(baseColorTexture=dict(index=0)))]
    document['extensionsUsed'] = [UNLIT]
    path = ASSETS / 'targets/eye_drone.glb'
    save_glb(path, document, data)
    print(f'{path.name}: {path.stat().st_size:,} bytes')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('modular_pack', type=Path)
    parser.add_argument('essentials_pack', type=Path)
    args = parser.parse_args()
    room(args.modular_pack / 'OBJ')
    target(args.essentials_pack / 'glTF')
