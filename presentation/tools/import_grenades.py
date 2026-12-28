"""Draw the grenade pictures and rebuild the grenade sounds from pinned open-source files.

The models and recordings come from zees-games/fc-weapons, all under CC0 1.0. See THIRD_PARTY_NOTICES.md.
The game shows a thrown grenade as a small spinning picture, so the app does not need the models themselves.

    python presentation/tools/import_grenades.py --source folder

The folder holds the files named in SOURCES. Needs Python 3.11, numpy, Pillow and soundfile.
"""
import argparse
import hashlib
from pathlib import Path
import shutil

import numpy as np
from PIL import Image

from gunkit import Model, linear, matrix, srgb, turn

COMMIT = '7a65054dcaecba700ac37989854effae0521d5b0'
ROOT = Path(__file__).resolve().parents[2]
PICTURES = ROOT / 'presentation/src/main/assets/grenades'
RAW = ROOT / 'app/src/main/res/raw'
SIZE = 192

SOURCES = {
    'frag_grenade.glb': 'cb40d69cb7d742d0bf8580234e32ddc8e7dbcdb1c8d1be761e06b0d7e6b6b14e',
    'flash_grenade.glb': 'ae001679fe44a549eb43354ac347a022327b918da90843f2a013068d912c994d',
    'smoke_grenade.glb': '888fc60062a0f1bf66947ff3a4eadb855c45758d57b8c5d679b12f278a98cf24',
    'frag_blast_0.ogg': 'e5b13ab1ffea555b4108e061604413dbd206bb17ebb53324a763119bc3aa252a',
    'flash_bang_0.ogg': '9b6ae80228db819e76c66e9a59328d458bed70be06ea354042de8fa08080640c',
    'smoke_hiss_0.ogg': '7f23c2ef6857a2c302fbff36a9a7f5922ff0cf79f7461d21e32cd02a686f9997',
}
SOUNDS = {'frag_blast_0': 'grenade_frag', 'flash_bang_0': 'grenade_flash', 'smoke_hiss_0': 'grenade_smoke'}


def picture(path):
    """Draws the model from the front and a little above, lit from the upper left."""
    model, side = Model(path), SIZE * 3
    view = matrix(turn(roll=-12)) @ matrix(turn(pitch=14)) @ matrix(turn(yaw=-32))
    parts = [p for i, n in enumerate(model.doc['nodes']) if 'mesh' in n for p in model.primitives(n['name'])]
    points = np.concatenate([p[0] for p in parts]) @ view.T
    low, high = points.min(0), points.max(0)
    scale = side * .92 / (high - low)[:2].max()
    color, depth = np.zeros((side, side, 4)), np.full((side, side), -np.inf)
    lights = [(np.array((-.5, .7, .6)), 2.6), (np.array((.8, .1, .5)), .9)]
    for position, normal, uv, index, number in parts:
        material = model.doc['materials'][number]
        base = material['pbrMetallicRoughness']
        texture = linear(np.asarray(model.image(base['baseColorTexture']), 'f8') / 255) * base.get('baseColorFactor', (1, 1, 1))[:3]
        flat = position @ view.T
        x = (flat[:, 0] - (low + high)[0] / 2) * scale + side / 2
        y = side / 2 - (flat[:, 1] - (low + high)[1] / 2) * scale
        facing = normal @ view.T
        shade = .55 + sum(power * np.clip(facing @ (d / np.linalg.norm(d)), 0, 1) for d, power in lights)
        shine = .5 * np.clip(facing @ (np.array((-.3, .5, .8)) / np.linalg.norm((.3, .5, .8))), 0, 1) ** 24
        for a, b, c in index:
            area = (x[b] - x[a]) * (y[c] - y[a]) - (x[c] - x[a]) * (y[b] - y[a])
            if area >= 0:  # The picture's y points down, so triangles that face us turn the other way.
                continue
            left, right = int(max(min(x[a], x[b], x[c]), 0)), int(min(max(x[a], x[b], x[c]), side - 1)) + 1
            top, bottom = int(max(min(y[a], y[b], y[c]), 0)), int(min(max(y[a], y[b], y[c]), side - 1)) + 1
            px, py = np.meshgrid(np.arange(left, right) + .5, np.arange(top, bottom) + .5)
            v = ((px - x[a]) * (y[c] - y[a]) - (x[c] - x[a]) * (py - y[a])) / area
            w = ((x[b] - x[a]) * (py - y[a]) - (px - x[a]) * (y[b] - y[a])) / area
            u = 1 - v - w
            z = u * flat[a, 2] + v * flat[b, 2] + w * flat[c, 2]
            box = slice(top, bottom), slice(left, right)
            seen = (u >= -1e-6) & (v >= -1e-6) & (w >= -1e-6) & (z > depth[box])
            if not seen.any():
                continue
            u, v, w = u[seen, None], v[seen, None], w[seen, None]
            place = u * uv[a] + v * uv[b] + w * uv[c]
            row = (place[:, 1] % 1 * texture.shape[0]).astype(int) % texture.shape[0]
            column = (place[:, 0] % 1 * texture.shape[1]).astype(int) % texture.shape[1]
            lit = texture[row, column] * (u * shade[a] + v * shade[b] + w * shade[c]) + u * shine[a] + v * shine[b] + w * shine[c]
            depth[box][seen] = z[seen]
            color[box][seen] = np.concatenate((srgb(lit), np.ones((len(lit), 1))), 1)
    color[..., :3] *= color[..., 3:]
    small = color.reshape(SIZE, 3, SIZE, 3, 4).mean((1, 3))
    small[..., :3] /= np.maximum(small[..., 3:], 1e-6)
    return Image.fromarray((np.clip(small, 0, 1) * 255 + .5).astype('u1'), 'RGBA')


def signals():
    """This project's own sounds: the warning beep of a grenade and the ringing after a flash."""
    import soundfile
    rate = 22_050
    t = np.arange(int(rate * .09)) / rate
    beep = np.sin(2 * np.pi * 1_850 * t) * np.minimum(1, np.minimum(t, t[-1] - t) / .008) * .6
    t = np.arange(int(rate * 2.4)) / rate
    ring = (np.sin(2 * np.pi * 4_200 * t) + .5 * np.sin(2 * np.pi * 4_216 * t)) * .22 * (1 - t / t[-1]) ** 1.6
    ring *= np.minimum(1, t / .05)
    for name, wave in (('grenade_beep', beep), ('grenade_ring', ring)):
        soundfile.write(RAW / f'{name}.ogg', wave.astype('f4'), rate, format='OGG', subtype='VORBIS')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--source', type=Path, required=True)
    source = parser.parse_args().source
    for name, digest in SOURCES.items():
        if hashlib.sha256((source / name).read_bytes()).hexdigest() != digest:
            raise SystemExit(f'{name} differs from fc-weapons {COMMIT}')
    PICTURES.mkdir(exist_ok=True)
    for kind in ('frag', 'flash', 'smoke'):
        picture(source / f'{kind}_grenade.glb').save(PICTURES / f'{kind}.webp', quality=88, method=6)
    for name, target in SOUNDS.items():
        shutil.copyfile(source / f'{name}.ogg', RAW / f'{target}.ogg')
    signals()
