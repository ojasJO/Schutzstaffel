"""Assemble the range GLBs from the extracted Quaternius OBJ and glTF packs."""
import argparse
from io import BytesIO
import json
import math
from functools import cache
from hashlib import sha256
from pathlib import Path
import struct


ASSETS = Path(__file__).resolve().parents[1] / 'src/main/assets'
UNLIT = 'KHR_materials_unlit'
# Overhead fixture bays matching RoofTile_Details positions (z = -1, -5, -9).
BAY_LIGHTS = (
    # (z, intensity, (r, g, b) tint)
    (-1.0, 1.15, (0.72, 0.87, 1.20)),
    (-5.4, 1.65, (1.28, 1.05, 0.70)),
    (-9.0, 1.10, (0.70, 0.88, 1.22)),
)


def spatial_bake(x, y, z):
    """Smooth per-vertex room lighting multiplier: overhead pools, corner AO, depth cue."""
    lr, lg, lb = 1.35, 1.42, 1.55
    dy = y - 2.60
    for lz, power, tint in BAY_LIGHTS:
        falloff = math.exp(-(x * x / 10.5 + (z - lz) * (z - lz) / 4.2 + dy * dy / 22.0))
        lr += power * falloff * tint[0]
        lg += power * falloff * tint[1]
        lb += power * falloff * tint[2]

    # Ambient occlusion in wall/floor/ceiling seams and back corners.
    side = max(0.0, min(1.0, (abs(x) - 2.0) / 2.2))
    floor_seam = max(0.0, min(1.0, (-0.80 - y) / 0.70))
    ceil_seam = max(0.0, min(1.0, (y - 2.00) / 0.75))
    back_wall = max(0.0, min(1.0, (-9.6 - z) / 2.6))
    ao = 1.0 - 0.28 * side * (0.35 + 0.65 * max(floor_seam, ceil_seam)) - 0.18 * side * back_wall - 0.12 * floor_seam
    ao = max(0.52, min(1.0, ao))

    # Subtle recession behind the target lane (z = -6) so the bay reads with depth.
    depth = 1.0 - 0.22 * max(0.0, min(1.0, (-7.2 - z) / 5.5))
    # Gentle floor bounce right under the hero target bay.
    lane_lift = 1.0 + 0.45 * math.exp(-(x * x / 5.0 + (z + 6.0) * (z + 6.0) / 5.0))
    scale = ao * depth * lane_lift
    return (lr * scale, lg * scale, lb * scale)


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
                sr, sg, sb = spatial_bake(*point)
                shaded = (min(1.0, color[0] * sr), min(1.0, color[1] * sg), min(1.0, color[2] * sb))
                key = (point, shaded)
                if key not in vertex_ids:
                    vertex_ids[key] = len(vertex_ids)
                    positions.extend(point)
                    colors.extend(shaded)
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
    dress_lane(document, data)
    save_glb(path, document, data)
    print(f'{path.name}: {len(indices)//3} triangles, {path.stat().st_size:,} bytes')


def dress_lane(document, data, megakit=None):
    """Add fixtures, a target backstop and floor markings to the existing room mesh."""
    positions, colors, indices = [], [], []

    def quad(points, color):
        first = len(positions) // 3
        for point in points:
            positions.extend(point)
            colors.extend(color)
        indices.extend(first + i for i in (0, 1, 2, 0, 2, 3))

    def panel(left, bottom, right, top, z, color):
        quad(((left, bottom, z), (right, bottom, z), (right, top, z), (left, top, z)), color)

    def strip(left, right, near, far, y, color):
        quad(((left, y, near), (right, y, near), (right, y, far), (left, y, far)), color)

    amber = (0.92, 0.49, 0.095)
    cool = (0.34, 0.73, 0.93)
    steel = (0.07, 0.10, 0.13)
    panel(-2.4, -1.28, 2.4, 2.25, -11.36, steel)
    for column in range(-4, 5):
        x = column * 0.49
        panel(x - 0.22, -1.19, x + 0.22, 2.15, -11.34, (0.11, 0.16, 0.20))
    for x in (-2.4, 2.3):
        panel(x, -1.26, x + 0.10, 2.22, -11.30, amber)
    panel(-2.3, 2.12, 2.3, 2.22, -11.30, amber)
    for x in (-1.85, 1.85):
        strip(x - 0.13, x + 0.13, -1.5, -10.6, -1.31, steel)
        for z in range(-2, -11, -1):
            strip(x - 0.035, x + 0.035, z, z - 0.67, -1.30, amber)
    for z in (-3.0, -5.4, -8.8):
        strip(-2.2, 2.2, z, z - 0.22, 2.49, steel)
        strip(-2.0, 2.0, z - 0.04, z - 0.18, 2.47, cool)

    if megakit is not None:
        props = (
            ('Prop_Computer', -2.15, -1.37, -5.1, 1.0, (0.14, 0.28, 0.34)),
            ('Prop_Computer', 2.15, -1.37, -7.5, 1.0, (0.20, 0.30, 0.35)),
            ('Prop_Crate3', -2.8, -0.84, -7.2, 1.0, (0.25, 0.29, 0.33)),
            ('Prop_Crate4', 2.85, -0.85, -6.5, 0.9, (0.33, 0.23, 0.13)),
        )
        for name, x, y, z, scale, tint in props:
            for a, b, c, paint in model(megakit / 'OBJ' / 'Props' / f'{name}.obj'):
                u = [b[i] - a[i] for i in range(3)]
                v = [c[i] - a[i] for i in range(3)]
                normal = (u[1]*v[2]-u[2]*v[1], u[2]*v[0]-u[0]*v[2], u[0]*v[1]-u[1]*v[0])
                length = math.hypot(*normal)
                if length < 1e-9:
                    continue
                light = 0.58 + (0.25 * abs(normal[1]) + 0.17 * abs(normal[2])) / length
                first = len(positions) // 3
                for vx, vy, vz in (a, b, c):
                    positions.extend((x + vx * scale, y + vy * scale, z + vz * scale))
                    colors.extend(light * (0.65 * channel + 0.35 * base) for channel, base in zip(tint, paint))
                indices.extend((first, first + 1, first + 2))

    fields = []
    for values, kind, component, width, target in (
        (positions, 'f', 5126, 3, 34962), (colors, 'f', 5126, 3, 34962),
        (indices, 'I', 5125, 1, 34963),
    ):
        view = len(document['bufferViews'])
        document['bufferViews'].append(dict(buffer=0, byteOffset=len(data),
                                            byteLength=len(values) * 4, target=target))
        data.extend(struct.pack(f'<{len(values)}{kind}', *values))
        accessor = dict(bufferView=view, componentType=component, count=len(values) // width,
                        type='VEC3' if width == 3 else 'SCALAR')
        if values is positions:
            accessor.update(min=[min(values[i::3]) for i in range(3)],
                            max=[max(values[i::3]) for i in range(3)])
        fields.append(len(document['accessors']))
        document['accessors'].append(accessor)
    position, color, index = fields
    document['meshes'][0]['primitives'].append(
        dict(attributes=dict(POSITION=position, COLOR_0=color), indices=index, material=0))


def relight_glb(path=ASSETS / 'environments' / 'training_bay.glb', megakit=None):
    """Re-bake COLOR_0 and add lane details to the original room."""
    raw = path.read_bytes()
    if sha256(raw).hexdigest() != '3d8bf6357cbfd626ff6ea36457b1be99780124ab900000a47e7905e39c938842':
        raise ValueError('Relight requires the original unmodified training_bay.glb from Git history')
    magic, version, _ = struct.unpack_from('<4sII', raw, 0)
    if magic != b'glTF' or version != 2:
        raise ValueError(f'{path} is not a GLB v2 file')
    json_len, json_type = struct.unpack_from('<I4s', raw, 12)
    if json_type != b'JSON':
        raise ValueError(f'{path} missing JSON chunk')
    doc = json.loads(raw[20:20 + json_len])
    bin_header = 20 + json_len
    bin_len, bin_type = struct.unpack_from('<I4s', raw, bin_header)
    if bin_type != b'BIN\0':
        raise ValueError(f'{path} missing BIN chunk')
    data = bytearray(raw[bin_header + 8:bin_header + 8 + bin_len])

    prim = doc['meshes'][0]['primitives'][0]
    pos_acc = doc['accessors'][prim['attributes']['POSITION']]
    col_acc = doc['accessors'][prim['attributes']['COLOR_0']]
    pos_bv = doc['bufferViews'][pos_acc['bufferView']]
    col_bv = doc['bufferViews'][col_acc['bufferView']]
    count = pos_acc['count']
    if col_acc['count'] != count or pos_acc['type'] != 'VEC3' or col_acc['type'] != 'VEC3':
        raise ValueError('Unexpected POSITION/COLOR_0 accessor layout')

    positions = struct.unpack_from(f'<{count * 3}f', data, pos_bv['byteOffset'])
    colors = struct.unpack_from(f'<{count * 3}f', data, col_bv['byteOffset'])
    updated = [0.0] * (count * 3)
    old_lum = new_lum = 0.0
    min_lum = 1.0
    max_lum = 0.0
    for i in range(count):
        base = i * 3
        x, y, z = positions[base], positions[base + 1], positions[base + 2]
        r, g, b = colors[base], colors[base + 1], colors[base + 2]
        sr, sg, sb = spatial_bake(x, y, z)
        nr, ng, nb = min(1.0, r * sr), min(1.0, g * sg), min(1.0, b * sb)
        updated[base], updated[base + 1], updated[base + 2] = nr, ng, nb
        old_lum += 0.2126 * r + 0.7152 * g + 0.0722 * b
        lum = 0.2126 * nr + 0.7152 * ng + 0.0722 * nb
        new_lum += lum
        min_lum = min(min_lum, lum)
        max_lum = max(max_lum, lum)

    struct.pack_into(f'<{count * 3}f', data, col_bv['byteOffset'], *updated)
    dress_lane(doc, data, megakit)
    save_glb(path, doc, data)
    print(f'{path.name}: relit {count} vertices, lum avg {old_lum/count:.3f} -> {new_lum/count:.3f} '
          f'(range {min_lum:.3f}..{max_lum:.3f}), {path.stat().st_size:,} bytes')


def target(source):
    from PIL import Image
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
    parser.add_argument('modular_pack', type=Path, nargs='?')
    parser.add_argument('essentials_pack', type=Path, nargs='?')
    parser.add_argument('--relight', type=Path, nargs='?', const=ASSETS / 'environments' / 'training_bay.glb',
                        help='Re-bake vertex colors on an existing training_bay.glb without changing geometry')
    parser.add_argument('--megakit', type=Path, help='Extracted MegaKit folder containing OBJ/Props')
    args = parser.parse_args()
    if args.relight is not None:
        relight_glb(args.relight, args.megakit)
    elif args.modular_pack is not None and args.essentials_pack is not None:
        room(args.modular_pack / 'OBJ')
        target(args.essentials_pack / 'glTF')
    else:
        parser.error('Provide both modular_pack and essentials_pack, or use --relight')
