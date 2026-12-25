"""Rebuild the gun collection from its pinned open-source files.

Models: Quaternius, "Low Poly Animated Guns" (CC0). Sounds: cues from zees-games/fc-weapons, cut from CC0
recordings. THIRD_PARTY_NOTICES.md lists every author. The converter is FBX2glTF 0.13.1 from godotengine.

    python presentation/tools/import_guns.py --pack "FPS Pack.zip" --fbx2gltf FBX2glTF.exe --sounds fc-weapons

Needs Python 3.11, numpy and soundfile. Each output model has rigid parts, baked colours and three clips:
Idle (2 s, resets every part), Fire (shorter than the 200 ms shot interval) and Reload (2 s, the server's reload).
"""
import argparse
import hashlib
import json
import math
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
from zipfile import ZipFile

import numpy as np

PACK_SHA256 = '1af9e37e9852dea6bb5e1db8b93a057e067e740083a5ba48e6bb13fc8d19ccaf'
SOUNDS_COMMIT = '7a65054dcaecba700ac37989854effae0521d5b0'
MAIN = Path(__file__).resolve().parents[1] / 'src/main'
RELOAD, FIRE, RATE = 2.0, .18, 30

# The pack stores its colours in Blender's own format only, so these follow the author's preview picture.
# length: size in scene units. mount: position, then yaw and pitch in degrees. grip: extra turn while reloading, as
# x, y, z, yaw, pitch, roll. fire and reload: (source clip, source start, source end, start, end).
# enter: (part, start, end, offset) brings a part in from outside. hide: parts that exist only between two times.
GUNS = {
    'smg': dict(
        source='P90', length=.92, mount=(.25, -.29, -.80, 14, 7), grip=(.02, .05, -.04, 18, 6, -20),
        colors={'Material.001': 0x4d4556, 'Material.003': 0x8a8296, 'Material.004': 0x8c82a0},
        fire=[('Fire', 0, .23, 0, FIRE)],
        reload=[('Reload', 0, .37, .25, .80), ('Reload', .43, .80, 1.0, 1.55)],
        sounds=dict(fire='smg', draw='rifle')),
    'pistol': dict(
        source='Pistol', length=.50, yaw=90, mount=(.22, -.20, -.74, 12, 5), grip=(-.03, .17, -.04, 32, 12, -14),
        colors={'Metal': 0x8b8c96, 'DarkerMetal': 0xa4a5b0, 'Wood': 0xb9803a, 'Magazine': 0x6b6c78,
                'Muzzle': 0xe2e2e8, 'Material.003': 0x74757e},
        fire=[('Fire', .22, .57, 0, FIRE)],
        reload=[('Reload', 0, .30, .20, .62), ('Reload', .42, .70, .95, 1.35), ('Slide', 0, .30, 1.45, 1.80)],
        sounds=dict(fire='pistol', draw='pistol')),
    'revolver': dict(
        source='Revolver', length=.54, mount=(.22, -.20, -.76, 12, 5), grip=(-.02, .06, .02, 32, 10, 14),
        colors={'Metal': 0xd4d6da, 'Black': 0x33333a, 'Wood': 0x8f4a34, 'BulletYellow': 0xd9a336, 'BulletTip': 0xb8683c},
        fire=[('Fire', .24, .70, 0, FIRE)],
        reload=[('Reload', 0, 1.90, .20, 1.80)],
        hide={'Quick': (.20, 1.80), 'Bullets': (.20, 2.0)},
        sounds=dict(fire='revolver', draw='pistol')),
    'rifle': dict(
        source='Rifle', length=1.42, mount=(.24, -.23, -.62, 9, 5), grip=(-.01, .0, -.10, 7, 4, 24),
        colors={'Black': 0x3a3a3e, 'BulletYellow': 0xd9a336, 'BulletOrange': 0xb8683c, 'Metal': 0xb9bdbf,
                'LightWood': 0xb6724b, 'DarkWood': 0x54412d, 'Barrels': 0xc3c6c9},
        fire=[('FireWOBullet', .33, 1.10, 0, FIRE)],
        reload=[('Reload', 0, 1.10, .62, 1.45)],
        enter=[('Magazine', .38, .72, (.10, .24, .22))], hide={'Magazine': (.38, 2.0)}, visible=['Magazine'],
        sounds=dict(fire='rifle', draw='rifle')),
    'shotgun': dict(
        source='Shotgun', length=1.36, mount=(.24, -.23, -.64, 9, 5), grip=(.02, .05, -.06, 9, 6, -34),
        colors={'Barrels': 0xd6d8da, 'DarkMetal': 0xb0b2b5, 'Black': 0x37373b, 'BulletRed': 0xd8342a,
                'BulletYellow': 0xe0a52c, 'Trigger': 0x4a4a50},
        fire=[('FireWBullet', .05, .44, 0, FIRE)],
        reload=[('Reload', 0, .23, 1.42, 1.78)],
        enter=[('Bullet', .25, .52, (.06, -.26, .10)), ('Bullet', .60, .87, (.06, -.26, .10)),
               ('Bullet', .95, 1.22, (.06, -.26, .10))],
        sounds=dict(fire='shotgun', draw='rifle')),
    'sniper': dict(
        source='SniperRifle', length=1.62, mount=(.24, -.24, -.66, 9, 5), grip=(.02, .02, -.08, 9, 5, -22),
        colors={'Green': 0x2d5a41, 'Black': 0x303034, 'Metal': 0x87898c, 'Barrel': 0x909296, 'Trigger': 0x55555b,
                'Magazine': 0x5c5d63, 'BulletYellow': 0xd9a336, 'BulletOrange': 0xb8683c},
        fire=[('FireWOBullet', .06, .37, 0, FIRE)],
        reload=[('Reload', 0, .42, .20, .85), ('Reload', .48, .90, 1.0, 1.75)],
        sounds=dict(fire='sniper', draw='rifle')),
}

# Android resource name: file in fc-weapons' sounds folder. Copied without changes.
CUES = {
    'mag_out': 'handling/ar15/cue_mag_out_0', 'mag_in': 'handling/ar15/cue_mag_slide_in_0',
    'mag_seat': 'handling/ar15/cue_mag_seat_0', 'charge_back': 'handling/ar15/cue_charge_back_0',
    'charge_forward': 'handling/ar15/cue_charge_fwd_0', 'pistol_mag_out': 'handling/pistol/cue_mag_out_0',
    'pistol_mag_in': 'handling/pistol/cue_mag_slide_in_0', 'pistol_mag_seat': 'handling/pistol/cue_mag_seat_0',
    'slide_back': 'handling/pistol/cue_rack_back_0', 'slide_forward': 'handling/pistol/cue_rack_fwd_0',
    'cylinder': 'handling/revolver/cue_cyl_twist_0', 'cylinder_load': 'handling/revolver/cue_round_tick_0',
    'bolt_lift': 'handling/bolt/cue_bolt_lift_0', 'bolt_back': 'handling/bolt/cue_bolt_back_0',
    'bolt_forward': 'handling/bolt/cue_bolt_fwd_0', 'bolt_down': 'handling/bolt/cue_bolt_down_0',
    'pump_back': 'handling/pump/cue_pump_back_0', 'pump_forward': 'handling/pump/cue_pump_fwd_0',
    'shell_one': 'shotgun/cue_shell_load_0', 'shell_two': 'shotgun/cue_shell_load_1',
    'shell_three': 'shotgun/cue_shell_load_2',
    'draw_pistol': 'pistol/cue_draw_0', 'draw_rifle': 'rifle/cue_draw_0',
}


def matrix(q):
    x, y, z, w = q
    return np.array([[1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
                     [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
                     [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)]])


def quaternion(m):
    """Unit quaternion of a rotation matrix, from the eigenvector form, which has no special cases."""
    k = np.array([[m[0, 0] - m[1, 1] - m[2, 2], m[1, 0] + m[0, 1], m[2, 0] + m[0, 2], m[2, 1] - m[1, 2]],
                  [m[1, 0] + m[0, 1], m[1, 1] - m[0, 0] - m[2, 2], m[2, 1] + m[1, 2], m[0, 2] - m[2, 0]],
                  [m[2, 0] + m[0, 2], m[2, 1] + m[1, 2], m[2, 2] - m[0, 0] - m[1, 1], m[1, 0] - m[0, 1]],
                  [m[2, 1] - m[1, 2], m[0, 2] - m[2, 0], m[1, 0] - m[0, 1], np.trace(m)]])
    q = np.linalg.eigh(k)[1][:, -1]
    return q if q[3] >= 0 else -q


def turn(yaw, pitch, roll=0):
    y, p, r = np.radians([yaw, pitch, roll])
    about = lambda axis, a: matrix([*(np.array(axis) * math.sin(a / 2)), math.cos(a / 2)])
    return about((0, 1, 0), y) @ about((1, 0, 0), p) @ about((0, 0, 1), r)


def slerp(a, b, u):
    if a @ b < 0:
        b = -b
    angle = math.acos(min(1, a @ b))
    q = a + (b - a) * u if angle < 1e-3 else (math.sin((1 - u) * angle) * a + math.sin(u * angle) * b)
    return q / np.linalg.norm(q)


class Source:
    """Reads a converted model and evaluates its rigid parts at any time of any clip."""

    def __init__(self, path):
        raw = path.read_bytes()
        size = struct.unpack('<I', raw[12:16])[0]
        self.doc, self.data = json.loads(raw[20:20 + size]), raw[28 + size:]
        self.nodes = self.doc['nodes']
        self.parent = {c: i for i, n in enumerate(self.nodes) for c in n.get('children', [])}
        self.clips = {a['name'].split('|')[-1]: a for a in self.doc['animations'] if a['samplers']}
        holder = next(n for n in self.nodes if 'mesh' in n)
        skin = self.doc['skins'][holder.get('skin', 0)]
        self.joints = skin['joints']
        self.inverse = self.read(skin['inverseBindMatrices']).reshape(-1, 4, 4).transpose(0, 2, 1)
        self.names = [self.nodes[i]['name'] for i in self.joints]
        self.triangles = {}  # part name: list of (corner positions, material name)
        for primitive in self.doc['meshes'][holder['mesh']]['primitives']:
            at = primitive['attributes']
            position, weight = self.read(at['POSITION']), self.read(at['WEIGHTS_0'])
            joint, material = self.read(at['JOINTS_0']), self.doc['materials'][primitive['material']]['name']
            for face in self.read(primitive['indices']).reshape(-1, 3):
                used = {self.names[j] for v in face for j, w in zip(joint[v], weight[v]) if w > .01}
                moving = used - {'Control'}
                if len(moving) > 1:
                    raise ValueError(f'{path.name}: a triangle spans {sorted(moving)}')
                self.triangles.setdefault(next(iter(moving), 'Control'), []).append((position[face], material))

    def read(self, index):
        a = self.doc['accessors'][index]
        v = self.doc['bufferViews'][a['bufferView']]
        kind = {5126: '<f4', 5123: '<u2', 5125: '<u4', 5121: 'u1'}[a['componentType']]
        width = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'MAT4': 16}[a['type']]
        start = v.get('byteOffset', 0) + a.get('byteOffset', 0)
        return np.frombuffer(self.data, kind, a['count'] * width, start).reshape(a['count'], width).astype(
            'i8' if kind != '<f4' else 'f8')

    def joints_at(self, clip, time):
        moved = {}
        for channel in (self.clips[clip]['channels'] if clip else []):
            sampler = self.clips[clip]['samplers'][channel['sampler']]
            key, value = self.read(sampler['input'])[:, 0], self.read(sampler['output'])
            i = int(np.clip(np.searchsorted(key, time) - 1, 0, max(0, len(key) - 2)))
            n = min(i + 1, len(key) - 1)
            u = float(np.clip((time - key[i]) / max(1e-9, key[n] - key[i]), 0, 1))
            target = channel['target']
            moved[target['node'], target['path']] = slerp(value[i], value[n], u) if target['path'] == 'rotation' \
                else value[i] + (value[n] - value[i]) * u

        def world(i):
            node, m = self.nodes[i], np.eye(4)
            get = lambda path, default: moved.get((i, path), np.array(node.get(path, default), float))
            m[:3, :3] = matrix(get('rotation', [0, 0, 0, 1])) * get('scale', [1, 1, 1])
            m[:3, 3] = get('translation', [0, 0, 0])
            return world(self.parent[i]) @ m if i in self.parent else m

        return {name: world(j) @ inv for name, j, inv in zip(self.names, self.joints, self.inverse)}

    def part_at(self, part, clip, time):
        # The author weighted moving parts equally to the body and their own bone, so use the same average.
        joints = self.joints_at(clip, time)
        return (joints['Control'] + joints[part]) / 2


def rigid(m):
    u, s, v = np.linalg.svd(m[:3, :3])
    r = u @ np.diag([1, 1, np.sign(np.linalg.det(u @ v))]) @ v
    return r, m[:3, 3], s.mean()


def smooth(t, start, end):
    u = min(1, max(0, (t - start) / (end - start)))
    return u * u * (3 - 2 * u)


class Writer:
    def __init__(self):
        self.data, self.views, self.access = bytearray(), [], []

    def add(self, values, kind, shape, bounds=False, normalized=False):
        array = np.asarray(values, kind)
        self.data.extend(b'\0' * (-len(self.data) % 4))
        self.views.append(dict(buffer=0, byteOffset=len(self.data), byteLength=array.nbytes))
        self.data.extend(array.tobytes())
        a = dict(bufferView=len(self.views) - 1, count=len(array), type=shape,
                 componentType={'<f4': 5126, '<u2': 5123, 'u1': 5121}[kind])
        if normalized:
            a['normalized'] = True
        if bounds:
            flat = array.reshape(len(array), -1)
            a.update(min=flat.min(0).tolist(), max=flat.max(0).tolist())
        self.access.append(a)
        return len(self.access) - 1


def build(name, gun, source):
    out = Writer()
    parts = ['Control'] + sorted(set(source.triangles) - {'Control'})
    rest = {p: source.part_at(p, None, 0) for p in parts}
    base = turn(gun.get('yaw', 0), 0)
    corners = {p: np.concatenate([t for t, _ in source.triangles[p]]) @ (base @ rest[p][:3, :3]).T +
               base @ rest[p][:3, 3] for p in parts}
    body = corners['Control']
    scale = gun['length'] / np.ptp(body[:, 2])
    origin = (corners['Trigger'].min(0) + corners['Trigger'].max(0)) / 2
    corners = {p: (c - origin) * scale for p, c in corners.items()}
    center = {p: (c.min(0) + c.max(0)) / 2 for p, c in corners.items()}
    nodes, meshes = [], []

    sun = np.array([-.35, .85, .40]) / np.linalg.norm([-.35, .85, .40])
    for p in parts:
        shape = corners[p].reshape(-1, 3, 3)
        normal = np.cross(shape[:, 1] - shape[:, 0], shape[:, 2] - shape[:, 0])
        normal /= np.linalg.norm(normal, axis=1, keepdims=True) + 1e-12
        light = .42 + .16 * normal[:, 1] + .50 * np.clip(normal @ sun, 0, None)
        rgb = np.array([[(gun['colors'][m] >> k & 255) / 255 for k in (16, 8, 0)] for _, m in source.triangles[p]])
        # The app draws without post-processing, so the stored values go to the screen as they are.
        color = np.clip(rgb ** 2.2 * light[:, None], 0, 1).repeat(3, 0) ** (1 / 2.2)
        vertex = np.c_[(shape.reshape(-1, 3) - center[p]).round(5), (color * 65535).round()]
        unique, index = np.unique(vertex, axis=0, return_inverse=True)
        alpha = np.full((len(unique), 1), 65535)
        meshes.append(dict(primitives=[dict(material=0, indices=out.add(index.reshape(-1), '<u2', 'SCALAR'), attributes=dict(
            POSITION=out.add(unique[:, :3], '<f4', 'VEC3', bounds=True),
            COLOR_0=out.add(np.c_[unique[:, 3:], alpha], '<u2', 'VEC4', normalized=True)))]))
        node = dict(name=p, mesh=len(meshes) - 1, translation=center[p].tolist())
        if p in gun.get('hide', {}) and p not in gun.get('visible', []):
            node['scale'] = [0, 0, 0]
        nodes.append(node)

    def pose(part, clip, time):
        """Position and rotation of a part in the finished model's space."""
        now, was = source.part_at(part, clip, time), rest[part]
        r0, t0, s0 = rigid(was)
        r1, t1, _ = rigid(now)
        r = base @ r1 @ r0.T @ base.T
        t = ((base @ t1 - origin) - r @ (base @ t0 - origin)) * scale
        return r @ center[part] + t, quaternion(r)

    def track(segments, time):
        """Source clip and time to show, holding between segments and resting outside them."""
        shown = (None, 0)
        for clip, a, b, start, end in segments:
            if time >= start:
                shown = (clip, a + (b - a) * min(1, (time - start) / (end - start)))
        last = segments[-1]
        return (None, 0) if time > last[4] and last[2] >= source_end(last[0]) - .01 else shown

    def source_end(clip):
        return max(source.read(s['input'])[-1, 0] for s in source.clips[clip]['samplers'])

    pivot = len(nodes)
    nodes += [dict(name='Pivot', children=list(range(pivot))),
              dict(name='Mount', children=[pivot], translation=list(gun['mount'][:3]),
                   rotation=quaternion(turn(*gun['mount'][3:])).tolist())]
    animations = []

    def clip(title, times, channels):
        shared = out.add(times, '<f4', 'SCALAR', bounds=True)
        sampler, channel = [], []
        for node, path, values in channels:
            sampler.append(dict(input=shared, output=out.add(values, '<f4', 'VEC4' if path == 'rotation' else 'VEC3')))
            channel.append(dict(sampler=len(sampler) - 1, target=dict(node=node, path=path)))
        animations.append(dict(name=title, samplers=sampler, channels=channel))

    # Idle moves the whole gun slightly and returns every part to rest, which also cancels an interrupted clip.
    x, y, z = gun['mount'][:3]
    still = [(pivot + 1, 'translation', [(x, y, z), (x, y + .006, z), (x, y, z)]),
             (pivot, 'translation', [(0, 0, 0)] * 3), (pivot, 'rotation', [(0, 0, 0, 1)] * 3)]
    for i, p in enumerate(parts):
        still += [(i, 'translation', [center[p]] * 3), (i, 'rotation', [(0, 0, 0, 1)] * 3),
                  (i, 'scale', [nodes[i].get('scale', (1, 1, 1))] * 3)]
    clip('Idle', [0, 1, 2], still)

    def sampled(title, length, segments, reload):
        times = np.linspace(0, length, round(length * (RATE if reload else 60)) + 1)
        channels = []
        for i, p in enumerate(parts):
            path = [pose(p, *track(segments, t)) for t in times]
            position, rotation = np.array([v[0] for v in path]), np.array([v[1] for v in path])
            for k in range(1, len(rotation)):
                if rotation[k] @ rotation[k - 1] < 0:
                    rotation[k] = -rotation[k]
            if reload:
                window = gun.get('hide', {}).get(p)
                entries = [e for e in gun.get('enter', []) if e[0] == p]
                for k, t in enumerate(times):
                    for n, (_, start, end, offset) in enumerate(entries):
                        after = entries[n + 1][1] if n + 1 < len(entries) else math.inf
                        if (start if n else -1) <= t < after:
                            position[k] = position[k] + np.array(offset) * (1 - smooth(t, start, end))
                if entries and not window:
                    window = (entries[0][1], length)
                if window:
                    channels.append((i, 'scale', [(1, 1, 1) if window[0] <= t < window[1] or
                                                  (t >= length and p in gun.get('visible', [])) or
                                                  (t >= length and p not in gun.get('hide', {})) else (0, 0, 0)
                                                  for t in times]))
            if np.ptp(position, axis=0).max() > 1e-5:
                channels.append((i, 'translation', position))
            if np.ptp(rotation, axis=0).max() > 1e-5:
                channels.append((i, 'rotation', rotation))
        if reload:
            hold = [smooth(t, .18, .42) * (1 - smooth(t, 1.72, 2)) for t in times]
            g = np.array(gun['grip'], float)
            channels += [(pivot, 'translation', [g[:3] * h for h in hold]),
                         (pivot, 'rotation', [quaternion(turn(*(g[3:] * h))) for h in hold])]
        else:
            # The author's recoil turns the gun. Add a short push toward the player.
            push = [max(0, math.sin(math.pi * (t / length) ** .45)) for t in times]
            channels.append((pivot, 'translation', [(0, 0, .035 * k) for k in push]))
        clip(title, times, channels)

    sampled('Fire', FIRE, gun['fire'], False)
    sampled('Reload', RELOAD, gun['reload'], True)

    doc = dict(asset=dict(version='2.0', generator='import_guns.py', copyright='CC0 1.0, Quaternius'),
               scene=0, scenes=[dict(nodes=[pivot + 1])], nodes=nodes, meshes=meshes,
               extensionsUsed=['KHR_materials_unlit'],
               materials=[dict(doubleSided=True, extensions=dict(KHR_materials_unlit={}))],
               buffers=[dict(byteLength=len(out.data))], bufferViews=out.views, accessors=out.access,
               animations=animations)
    head = json.dumps(doc, separators=(',', ':')).encode()
    head += b' ' * (-len(head) % 4)
    out.data.extend(b'\0' * (-len(out.data) % 4))
    target = MAIN / 'assets/guns' / f'{name}.glb'
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(struct.pack('<4sIII4s', b'glTF', 2, 28 + len(head) + len(out.data), len(head), b'JSON') + head +
                       struct.pack('<I4s', len(out.data), b'BIN\0') + out.data)
    print(f'{target.name}: {sum(map(len, source.triangles.values()))} triangles, {len(parts)} parts, '
          f'{target.stat().st_size} bytes')


def sounds(checkout):
    import soundfile
    commit = subprocess.check_output(['git', '-C', checkout, 'rev-parse', 'HEAD'], text=True).strip()
    if commit != SOUNDS_COMMIT:
        raise ValueError(f'Expected fc-weapons {SOUNDS_COMMIT}, found {commit}')
    root, raw = checkout / 'addons/fc_weapons/assets/sounds', MAIN / 'res/raw'
    for name, path in CUES.items():
        shutil.copyfile(root / f'{path}.ogg', raw / f'{name}.ogg')
    for name, gun in GUNS.items():
        layers = []
        for layer, gain in (('attack_0', 1), ('body_0', 1), ('tail_outdoor_0', .7)):
            wave, rate = soundfile.read(root / gun['sounds']['fire'] / f'{layer}.ogg', always_2d=True)
            layers.append(wave.mean(1) * gain)
        mix = np.zeros(int(rate * .55))
        for wave in layers:
            mix[:len(wave)] += wave[:len(mix)]
        fade = int(rate * .2)
        mix[-fade:] *= np.linspace(1, 0, fade) ** 2
        # One mixed file per shot keeps rapid fire within SoundPool's stream limit.
        soundfile.write(raw / f'fire_{name}.ogg', (mix * (.89 / np.abs(mix).max())).astype('f4'), rate,
                        format='OGG', subtype='VORBIS')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--pack', type=Path, required=True)
    parser.add_argument('--fbx2gltf', type=Path, required=True)
    parser.add_argument('--sounds', type=Path, help='checkout of fc-weapons at the pinned commit')
    args = parser.parse_args()
    if hashlib.sha256(args.pack.read_bytes()).hexdigest() != PACK_SHA256:
        raise SystemExit('Unexpected gun pack checksum')
    with tempfile.TemporaryDirectory() as work, ZipFile(args.pack) as archive:
        for gun_name, spec in GUNS.items():
            fbx, glb = Path(work) / f'{gun_name}.fbx', Path(work) / f'{gun_name}.glb'
            fbx.write_bytes(archive.read(f'FPS Pack/FBX/{spec["source"]}.fbx'))
            subprocess.run([args.fbx2gltf.resolve(), '-b', '-i', fbx, '-o', glb.with_suffix('')], check=True,
                           stdout=subprocess.DEVNULL)
            build(gun_name, spec, Source(glb))
    if args.sounds:
        sounds(args.sounds)
