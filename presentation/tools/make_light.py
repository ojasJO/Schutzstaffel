"""Bake the studio light that the guns reflect.

    python presentation/tools/make_light.py studio_small_09_1k.hdr

The picture is Poly Haven's "Studio Small 09" (CC0). The output holds what Filament needs and nothing else: nine
irradiance coefficients (27 little-endian floats), then the reflection cube from sharp to rough, six faces a level, in
R11F_G11F_B10F. Studio.kt reads it. Needs Python 3.11 and numpy.
"""
from pathlib import Path
import sys

import numpy as np

SIZE, LEVELS, SAMPLES = 128, 6, 256
OUT = Path(__file__).resolve().parents[1] / 'src/main/assets/light/studio.bin'


def load(path):
    """Radiance .hdr with run-length encoded rows."""
    raw = path.read_bytes()
    at = raw.index(b'\n\n') + 2
    end = raw.index(b'\n', at)
    _, height, _, width = raw[at:end].split()
    height, width, at = int(height), int(width), end + 1
    out = np.zeros((height, width, 4), 'u1')
    for y in range(height):
        if raw[at:at + 2] != b'\2\2':
            raise ValueError('Unexpected row format')
        at += 4
        for channel in range(4):
            x = 0
            while x < width:
                n = raw[at]
                if n > 128:
                    out[y, x:x + n - 128, channel] = raw[at + 1]
                    x, at = x + n - 128, at + 2
                else:
                    out[y, x:x + n, channel] = np.frombuffer(raw, 'u1', n, at + 1)
                    x, at = x + n, at + 1 + n
    return out[..., :3] * np.ldexp(1.0, out[..., 3:].astype(int) - 136)


def halved(image):
    return (image[0::2, 0::2] + image[1::2, 0::2] + image[0::2, 1::2] + image[1::2, 1::2]) / 4


def look(levels, direction, level):
    """Samples the picture in a direction, from a smaller copy for a wider beam."""
    out = np.zeros(direction.shape)
    level = np.clip(np.round(level), 0, len(levels) - 1).astype(int)
    u = np.arctan2(direction[..., 0], -direction[..., 2]) / (2 * np.pi) + .5
    v = np.arccos(np.clip(direction[..., 1], -1, 1)) / np.pi
    for i in np.unique(level):
        image, use = levels[i], level == i
        h, w = image.shape[:2]
        x, y = u[use] * w - .5, np.clip(v[use] * h - .5, 0, h - 1.001)
        x0, y0 = np.floor(x).astype(int), np.floor(y).astype(int)
        fx, fy = (x - x0)[:, None], (y - y0)[:, None]
        row = lambda r: image[r, x0 % w] * (1 - fx) + image[r, (x0 + 1) % w] * fx
        out[use] = row(y0) * (1 - fy) + row(np.minimum(y0 + 1, h - 1)) * fy
    return out


def faces(size):
    t, s = np.mgrid[0:size, 0:size] * 2.0 / size + 1 / size - 1
    one = np.ones_like(s)
    cube = [(one, -t, -s), (-one, -t, s), (s, one, t), (s, -one, -t), (s, -t, one), (-s, -t, -one)]
    d = np.stack([np.stack(f, 2) for f in cube])
    return d / np.linalg.norm(d, axis=-1, keepdims=True)


def packed(color):
    def small(v, bits):
        v = np.clip(v, 0, 60000)
        e = np.clip(np.floor(np.log2(np.maximum(v, 1e-9))), -14, 15)
        m = np.floor((v / 2 ** e - 1) * 2 ** bits + .5)
        value = ((e + 15) * 2 ** bits + m).astype('u4')
        return np.where(v < 2.0 ** -14, 0, value).astype('u4')
    return (small(color[..., 0], 6) | small(color[..., 1], 6) << 11 | small(color[..., 2], 5) << 22).astype('<u4')


def main(path):
    image = load(path)
    image = np.minimum(image, 40)
    levels = [image]
    while levels[-1].shape[0] > 4:
        levels.append(halved(levels[-1]))
    h, w = levels[3].shape[:2]
    lat, lon = (np.arange(h) + .5) / h * np.pi, ((np.arange(w) + .5) / w - .5) * 2 * np.pi
    lat, lon = np.meshgrid(lat, lon, indexing='ij')
    sky = np.stack([np.sin(lat) * np.sin(lon), np.cos(lat), -np.sin(lat) * np.cos(lon)], -1).reshape(-1, 3)
    solid = (np.sin(lat) * (np.pi / h) * (2 * np.pi / w)).reshape(-1, 1)
    radiance = levels[3].reshape(-1, 3)
    scale = 1 / ((radiance * solid).sum(0).mean() / (4 * np.pi))
    levels, radiance = [level * scale for level in levels], radiance * scale

    normal = faces(12).reshape(-1, 3)
    irradiance = np.maximum(normal @ sky.T, 0) @ (radiance * solid) / np.pi
    x, y, z = normal.T
    basis = np.stack([0 * x + 1, y, z, x, y * x, y * z, 3 * z * z - 1, z * x, x * x - y * y], 1)
    harmonics = np.linalg.lstsq(basis, irradiance, rcond=None)[0]

    i = np.arange(SAMPLES)
    bits = np.array([int(f'{k:032b}'[::-1], 2) for k in i]) / 2 ** 32
    angle = 2 * np.pi * (i + .5) / SAMPLES
    chunks = [np.round(harmonics, 6).astype('<f4').tobytes()]
    for level in range(LEVELS):
        size = SIZE >> level
        n = faces(size)
        lod = level / (LEVELS - 1)
        rough = (1 - np.sqrt(1 - lod)) ** 2
        texel = 4 * np.pi / (levels[0].shape[0] * levels[0].shape[1])
        if rough == 0:
            color = look(levels, n, np.full(n.shape[:-1], np.log2(levels[0].shape[1] / 4 / SIZE)))
        else:
            up = np.where(np.abs(n[..., 1:2]) < .99, [0, 1.0, 0], [1.0, 0, 0])
            tangent = np.cross(up, n)
            tangent /= np.linalg.norm(tangent, axis=-1, keepdims=True)
            other = np.cross(n, tangent)
            total, weight = np.zeros(n.shape), 0
            for u, a in zip(bits, angle):
                cos = np.sqrt((1 - u) / (1 + (rough * rough - 1) * u))
                sin = np.sqrt(1 - cos * cos)
                ahead = 2 * cos * cos - 1
                if ahead <= 0:
                    continue
                half = tangent * (sin * np.cos(a)) + other * (sin * np.sin(a)) + n * cos
                spread = rough * rough / (np.pi * ((rough * rough - 1) * cos * cos + 1) ** 2) / 4
                wide = .5 * np.log2(max(1, 4 / (SAMPLES * spread) / texel))
                total += look(levels, 2 * cos * half - n, np.full(n.shape[:-1], wide)) * ahead
                weight += ahead
            color = total / weight
        # Rows first, then faces, because the app uploads one row of all faces at a time.
        chunks.append(packed(color).swapaxes(0, 1).tobytes())
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_bytes(b''.join(chunks))
    print(f'{OUT.name}: {OUT.stat().st_size // 1024} KB, average light {harmonics[0].round(2)}')


if __name__ == '__main__':
    main(Path(sys.argv[1]))
