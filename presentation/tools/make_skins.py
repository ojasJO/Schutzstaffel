"""Paint the gun finishes. Every pattern is this project's own work.

    python presentation/tools/make_skins.py [--only rifle] [--finish bengal]

Run after import_guns.py. Patterns are functions of the position on the gun in metres, not of its texture layout, so
they run across parts without seams. Wear and small details come from the gun's own colour texture.
Needs Python 3.11, numpy and Pillow.
"""
import argparse
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter

from gunkit import Model, linear, srgb

ASSETS = Path(__file__).resolve().parents[1] / 'src/main/assets'

# Boxes that keep the original surface, as (low x y z, high x y z): barrels, wooden grips and optics.
ANY = 9
KEEP = {
    'rifle': [((-ANY, -ANY, -ANY), (ANY, ANY, -.362))],
    'carbine': [((-ANY, -ANY, -ANY), (ANY, ANY, -.372))],
    'smg': [((-ANY, -ANY, -ANY), (ANY, ANY, -.352))],
    'pistol': [((-ANY, -ANY, -ANY), (ANY, ANY, -.142)), ((-ANY, -ANY, -.046), (ANY, .032, ANY))],
    'revolver': [((-ANY, -ANY, .004), (ANY, .006, ANY))],
    'shotgun': [((-ANY, -ANY, -ANY), (ANY, ANY, -.482))],
    'sniper': [((-ANY, -ANY, -ANY), (ANY, ANY, -.512))],
}


def grain(p, seed=0):
    """Smooth 3D noise from 0 to 1."""
    cell = np.floor(p).astype('i8')
    f = p - cell
    f = f * f * f * (f * (f * 6 - 15) + 10)

    def corner(dx, dy, dz):
        h = (cell[:, 0] + dx) * 374761393 + (cell[:, 1] + dy) * 668265263 + (cell[:, 2] + dz) * 2147483647 + seed * 974711
        h = (h ^ (h >> 13)) * 1274126177 & 0xffffffff
        return ((h ^ (h >> 16)) & 0xffff) / 65535

    x, y, z = f.T
    mix = lambda a, b, t: a + (b - a) * t
    return mix(mix(mix(corner(0, 0, 0), corner(1, 0, 0), x), mix(corner(0, 1, 0), corner(1, 1, 0), x), y),
               mix(mix(corner(0, 0, 1), corner(1, 0, 1), x), mix(corner(0, 1, 1), corner(1, 1, 1), x), y), z)


def layers(p, seed=0, count=4):
    total = sum(grain(p * 2 ** i + 17.3 * i, seed + i) * .5 ** i for i in range(count))
    return total / sum(.5 ** i for i in range(count))


def step(v, low, high):
    u = np.clip((v - low) / (high - low), 0, 1)
    return u * u * (3 - 2 * u)


def rgb(value):
    return np.array([(value >> k & 255) / 255 for k in (16, 8, 0)])


def ramp(v, *stops):
    at = [s[0] for s in stops]
    color = np.array([rgb(s[1]) for s in stops])
    return np.stack([np.interp(v, at, color[:, c]) for c in range(3)], 1)


def blend(a, b, amount):
    return a + (b - a) * np.asarray(amount)[:, None]


def solid(value, like):
    return np.tile(rgb(value), (len(like), 1))


# Each finish takes positions with the side mirrored, and how far along the gun they are (0 muzzle, 1 stock).
def gold(p, s):
    warp = p * 40 + 1.8 * np.stack([layers(p * 34, k, 2) for k in (1, 2, 3)], 1)
    vine = np.abs(np.sin(15 * layers(warp, 5, 2)))
    color = ramp(layers(p * 9, 8), (0, 0xd99a2b), (.5, 0xf2c14e), (1, 0xffdf8c))
    return blend(color, solid(0x7a4a10, p), .7 * (1 - step(vine, .08, .30)))


def ember(p, s):
    heat = s * 1.35 - .30 + .55 * (layers(p * (20, 34, 11), 11) - .5) + .9 * p[:, 1]
    color = ramp(heat, (0, 0x0c0a0c), (.22, 0x1b0b10), (.42, 0x7d0f16), (.60, 0xe03a10), (.78, 0xff8a14), (1, 0xffd34a))
    spark = step(layers(p * 160, 31, 2), .74, .80) * step(heat, .10, .30) * (1 - step(heat, .5, .7))
    return blend(color, solid(0xffb03a, p), spark)


def bengal(p, s):
    bend = layers(p * (14, 22, 14), 41)
    wave = np.sin(230 * (p[:, 2] + .55 * p[:, 1]) + 15 * bend)
    width = .30 + .75 * (layers(p * 34, 47, 2) - .5) - 2.0 * np.clip(p[:, 1] - .03, -.05, .05)
    fur = ramp(p[:, 1] + .03 * (bend - .5), (-.09, 0xffe3b0), (-.02, 0xffa62b), (.07, 0xe8650c))
    fur *= (1 - .12 * layers(p * (260, 260, 60), 53, 2))[:, None]
    return blend(fur, solid(0x120d0b, p), step(wave, width, width + .22))


def whiteout(p, s):
    size = .0062
    q = (np.floor(p / size) + .5) * size
    a, b = layers(q * 30, 61, 3), layers(q * 48, 67, 2)
    color = solid(0xe9edf0, p)
    for level, noise, shade in ((.52, a, 0xaebac4), (.60, b, 0x6d7f90), (.68, a, 0x2f3d4c)):
        color = blend(color, solid(shade, p), noise > level)
    edge = np.abs((p / size) % 1 - .5).max(1)
    return color * (1 - .10 * step(edge, .42, .5))[:, None]


def thicket(p, s):
    q = p + .010 * np.stack([layers(p * 60, k, 2) - .5 for k in (71, 72, 73)], 1)
    color = solid(0x77743f, p)
    for seed, level, shade in ((74, .52, 0x3f5a2c), (75, .56, 0x4d3823), (76, .62, 0x15180f)):
        color = blend(color, solid(shade, p), step(layers(q * 27, seed, 3), level, level + .012))
    return color


def bloom(p, s):
    v = layers(p * (22, 26, 13), 81, 3) + .10 * layers(p * 90, 85, 2) - .05
    return ramp(v, (.24, 0xf0c36a), (.36, 0xd98a3d), (.43, 0xa04a8c), (.50, 0x5a3cc4), (.58, 0x1f6fe0), (.68, 0x37b6e6), (.80, 0xb9c4cc))


def nightdrive(p, s):
    sky = ramp(p[:, 1] + .03 * (layers(p * 20, 91) - .5), (-.12, 0xff4f9a), (-.03, 0x8a2be2), (.05, 0x24125c), (.11, 0x0a0a24))
    line = lambda v, gap: np.abs((v / gap + .5) % 1 - .5) * gap
    near = np.minimum(line(p[:, 2] + .18 * p[:, 1], .030), line(p[:, 1] - .004, .024))
    glow = np.exp(-(near / .0022) ** 2) * .35 + (near < .0007)
    star = step(layers(p * 210, 97, 1), .90, .94) * step(p[:, 1], .02, .05)
    return blend(blend(sky, solid(0x3ff3ff, p), np.clip(glow, 0, 1)), solid(0xffffff, p), star)


def signal(p, s):
    lean = p[:, 2] + .6 * np.abs(((p[:, 1] + .5) / .06) % 2 - 1) * .06
    panel = np.floor(lean / .058)
    pick = np.modf(np.abs(np.sin(panel * 12.9898 + 4.1) * 43758.5453))[0]
    color = blend(solid(0xf2f1ec, p), solid(0xff6a13, p), pick > .62)
    color = blend(color, solid(0x24262a, p), (pick > .40) & (pick <= .54))
    inside = (lean / .058) % 1
    color = blend(color, solid(0x24262a, p), (inside < .022) | ((inside > .10) & (inside < .125) & (pick <= .40)))
    hatch = ((p[:, 2] + p[:, 1]) / .006) % 1 < .45
    return blend(color, solid(0xd9d7d0, p), hatch & (pick < .16) & (inside > .3))


def damascus(p, s):
    q = p * (30, 30, 12) + 1.3 * np.stack([layers(p * 18, k, 2) for k in (101, 102, 103)], 1)
    ring = .5 + .5 * np.sin(62 * layers(q, 104, 3))
    return ramp(ring + .10 * (layers(p * 300, 109, 1) - .5), (0, 0x5a5f66), (.45, 0x868c93), (.75, 0xb7bdc3), (1, 0xdfe4e8))


# name: (function, whether the painted surface is bare metal)
FINISHES = {
    'gold': (gold, True), 'ember': (ember, False), 'bengal': (bengal, False), 'whiteout': (whiteout, False),
    'thicket': (thicket, False), 'bloom': (bloom, True), 'nightdrive': (nightdrive, False), 'signal': (signal, False),
    'damascus': (damascus, True),
}


def positions(model, size):
    """The point on the gun that each pixel of its texture sheet shows, and which pixels take paint."""
    width, height = size
    at, known, coated = np.zeros((height, width, 3)), np.zeros((height, width), bool), np.zeros((height, width), bool)
    paint = next(i for i, m in enumerate(model.doc['materials']) if m.get('name') == 'Paint')
    home = np.linalg.inv(model.world[model.index['Pivot']])
    for i, node in enumerate(model.doc['nodes']):
        if 'mesh' not in node:
            continue
        # Hidden parts have no size in the rest pose. They hold no painted surface.
        if node.get('scale') == [0, 0, 0]:
            continue
        for position, _, uv, index, material in model.primitives(node['name']):
            if material != paint:
                continue
            point = position @ home[:3, :3].T + home[:3, 3]
            pixel = uv * (width, height) - .5
            for face in index:
                corner, spot = pixel[face], point[face]
                x0, y0 = np.floor(corner.min(0) - .5).astype(int).clip(0)
                x1, y1 = np.ceil(corner.max(0) + .5).astype(int) + 1
                x1, y1 = min(x1, width), min(y1, height)
                e1, e2 = corner[1] - corner[0], corner[2] - corner[0]
                area = e1[0] * e2[1] - e1[1] * e2[0]
                if abs(area) < 1e-9 or x0 >= x1 or y0 >= y1:
                    continue
                x, y = np.meshgrid(np.arange(x0, x1) - corner[0, 0], np.arange(y0, y1) - corner[0, 1])
                b, c = (x * e2[1] - y * e2[0]) / area, (y * e1[0] - x * e1[1]) / area
                # Half a pixel of overlap closes the gaps between neighbouring triangles.
                slack = .6 * (abs(e1).max() + abs(e2).max()) / abs(area)
                inside = (b >= -slack) & (c >= -slack) & (b + c <= 1 + slack)
                box = slice(y0, y1), slice(x0, x1)
                at[box][inside] = (spot[0] + b[..., None] * (spot[1] - spot[0]) + c[..., None] * (spot[2] - spot[0]))[inside]
                known[box] |= inside
                coated[box] |= inside & (node['name'] != 'Scope')
    return at, known, coated


def blurred(value, radius):
    image = Image.fromarray((np.clip(value, 0, 1) * 255).astype('u1'))
    return np.asarray(image.filter(ImageFilter.GaussianBlur(radius)), float) / 255


def spread(image, known, rounds=6):
    """Grows painted areas a few pixels so that smaller mipmaps do not pick up the empty background."""
    image, known = image.copy(), known.copy()
    for _ in range(rounds):
        for axis, move in ((0, 1), (0, -1), (1, 1), (1, -1)):
            near, valid = np.roll(image, move, axis), np.roll(known, move, axis)
            fill = valid & ~known
            image[fill] = near[fill]
            known |= fill
    image[~known] = image[known].mean(0)
    return image


def save(path, image, quality):
    path.parent.mkdir(parents=True, exist_ok=True)
    Image.fromarray((np.clip(image, 0, 1) * 255 + .5).astype('u1')).save(path, quality=quality, optimize=True)


def paint(name, finishes):
    model = Model(ASSETS / f'guns/{name}.glb')
    material = next(m for m in model.doc['materials'] if m.get('name') == 'Paint')
    base = material['pbrMetallicRoughness']
    color = np.asarray(model.image(base['baseColorTexture']), float) / 255
    surface = np.asarray(model.image(base['metallicRoughnessTexture']), float) / 255
    at, known, cover = positions(model, color.shape[1::-1])
    for low, high in KEEP[name]:
        cover &= ~((at >= low) & (at <= high)).all(2)
    light = color.mean(2)
    around = blurred(np.where(known, light, 0), 14) / np.maximum(blurred(known.astype(float), 14), .05)
    relief = np.clip((light + .03) / (around + .03), .4, 2.2)
    worn = step(relief, 1.55, 2.0) * cover
    point = at[cover]
    along = (point[:, 2] - at[known][:, 2].min()) / np.ptp(at[known][:, 2])
    side = np.c_[np.abs(point[:, 0]), point[:, 1:]]
    total = 0
    for finish in finishes:
        pattern, _ = FINISHES[finish]
        image = color.copy()
        shade = np.clip(relief, .5, 1.25) ** .8
        coat = srgb(linear(np.clip(pattern(side, along), 0, 1)) * shade[cover][:, None])
        image[cover] = blend(coat, np.clip(color[cover] * 1.4 + .12, 0, 1), .75 * worn[cover])
        target = ASSETS / f'skins/{name}/{finish}.jpg'
        save(target, spread(image, known), 82)
        total += target.stat().st_size
    for title, metal, low, high in (('metal', 1, .16, .42), ('paint', 0, .34, .62)):
        coated = surface.copy()
        rough = np.clip(low + (high - low) * surface[..., 1] / max(surface[..., 1][known].max(), .01), 0, 1)
        coated[cover, 1] = rough[cover]
        coated[cover, 2] = metal + (1 - metal) * worn[cover]
        target = ASSETS / f'skins/{name}/surface_{title}.jpg'
        save(target, spread(coated, known), 80)
        total += target.stat().st_size
    print(f'{name}: {len(finishes)} finishes, {total // 1024} KB')


def swatches():
    y, z = np.mgrid[.075:-.045:96j, -.20:-.02:144j]
    p = np.stack([np.full(y.size, .02), y.ravel(), z.ravel()], 1)
    for finish, (pattern, _) in FINISHES.items():
        save(ASSETS / f'skins/{finish}.jpg', np.clip(pattern(p, (z.ravel() + .2) / .18), 0, 1).reshape(96, 144, 3), 85)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--only', nargs='*', default=list(KEEP))
    parser.add_argument('--finish', nargs='*', default=list(FINISHES))
    args = parser.parse_args()
    swatches()
    for gun in args.only:
        paint(gun, args.finish)
