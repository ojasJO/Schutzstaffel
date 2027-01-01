"""Rebuild the gun collection, its attachments and its sounds from pinned open-source files.

Models and sounds come from zees-games/fc-weapons. THIRD_PARTY_NOTICES.md lists the original author and licence of
each one. Run make_skins.py afterwards, because the finishes are painted onto these models.

    python presentation/tools/import_guns.py --source fc-weapons/addons/fc_weapons/assets [--sounds]

Needs Python 3.11, numpy and Pillow (soundfile for --sounds). Lengths are metres, the muzzle points to -z.
Each gun has separate moving parts, empty Muzzle and Optic nodes that hold attachments, an Eye node behind its iron
sights, and three clips: Idle (resets every part), Fire (shorter than the 200 ms shot interval) and Reload (2 s, the
authority's reload).
"""
import argparse
import hashlib
import math
from pathlib import Path
import shutil

import numpy as np

from gunkit import Model, Writer, jpeg, matrix, multiply, sheet, turn

COMMIT = '7a65054dcaecba700ac37989854effae0521d5b0'
MAIN = Path(__file__).resolve().parents[1] / 'src/main'
RELOAD, FIRE = 2.0, .18

SOURCES = {
    'models/rifle.glb': 'f50a63a45572ea1b8201eacded2fea87852c8813e0ff5f5a1c7e8304cdd92587',
    'models/carbine.glb': 'b7e63afa3a20080fa5f1492fca2e0256ff811cc1fa5bc886a56cb2a3ff727536',
    'models/smg.glb': '56190fc9905d665e039ff00d4b48ea5baa5e5304b8b1f3630da489e1c74a3ac0',
    'models/pistol_ph.glb': 'dd52596b3e001c0e3b749416f0e68156171129e8b17b06e86bd15576767ef0e3',
    'models/revolver.glb': '7c48b9d2a7fafec487b5354466b903ae2c4df06c44bea7ed762d685034e1f1da',
    'models/pump_shotgun.glb': 'b14b8c457ef574462e40a417d4c610bb444d7db13048109fcf39d833290f216e',
    'models/marksman.glb': '5d57ff4cf649a8a7446c3c68f68fee48fea2484242d8424dde2df2309d72fdb0',
    'attachments/suppressor.glb': '1c9f1e7058943cd02752ac19d3985d83b8d34f8928b5550154a6083aa429bb54',
    'attachments/compensator.glb': '0ace189c5bca620e913c0d7ee05e6d071b6b06b2e59eccc27846d5c6c9635491',
    'attachments/red_dot.glb': '565c098b812671ee61484d3915b2bb8a0a4303355f1ede98e240bff3ab4a7570',
    'attachments/holo.glb': '37fca10e0002a95e32a8cc52c134485e57bdb9041a5ddeb86be29413d1d67f12',
    'attachments/prism_3x.glb': 'dca90d3a78ac74b0145b6e22996993f48fa349911919d5cc1a0a32e1b2ecf9f0',
}

# source: file name. marks: makers' names to remove, as left, top, right, bottom in the combined sheet. tone: darkens pale metal. cells: which source materials share the sheet, and their size in pixels.
# parts: moving part and its source nodes; every other node joins Body. irons: hidden while a sight is fitted.
# optic: position and size of a fitted sight, and the part that carries it. mount: position, yaw and pitch in the hand.
# grip: how the whole gun moves during a reload, as x, y, z, yaw, pitch, roll.
GUNS = {
    'rifle': dict(
        source='rifle', credit='Lamoot, CC0 1.0', cells=[([0], 1024)],
        parts=dict(Magazine=['magazine'], Bolt=['bolt']), irons=[],
        muzzle=(0, .029, -.573), optic=((0, .058, -.077), 1.4, 'Body'),
        mount=(.135, -.150, -.33, 8, 4), grip=(-.030, .035, -.02, 12, 13, -24),
        reload=dict(kind='magazine', drop=(0, -.24, .03), tilt=-22, bolt=(0, 0, .075)), kick=(.016, 1.6)),
    'carbine': dict(
        source='carbine', credit='SpatialNeglect, CC BY 4.0', tone=.36, cells=[([0], 1024)],
        parts=dict(Magazine=['magazine'], Bolt=['bolt']), irons=['rear_base', 'rear_ring'],
        muzzle=(-.001, .051, -.477), optic=((-.001, .086, -.036), 1.1, 'Body'),
        mount=(.135, -.165, -.33, 8, 4), grip=(-.030, .040, -.02, 12, 13, -24),
        reload=dict(kind='magazine', drop=(0, -.24, .01), tilt=0, bolt=(0, 0, .040)), kick=(.013, 1.2)),
    'smg': dict(
        source='smg', credit='Rotuma, CC BY 4.0', tone=.32, cells=[([0], 1024), ([1], 512)],
        parts=dict(Magazine=['magazine'], Bolt=['bolt']),
        irons=['rear_base', 'rear_ring', 'front_tower', 'front_hood', 'front_post', 'front_bead'],
        muzzle=(0, .0345, -.387), optic=((0, .114, -.078), 1.2, 'Body'),
        mount=(.130, -.175, -.33, 9, 4), grip=(-.030, .040, -.02, 12, 13, -24),
        reload=dict(kind='magazine', drop=(0, -.24, -.02), tilt=0, bolt=(0, 0, .050)), kick=(.010, .9)),
    'pistol': dict(
        source='pistol_ph', credit='Mateusz Sadek (Poly Haven), CC0 1.0', cells=[([0], 1024)],
        parts=dict(Magazine=['magazine'], Slide=['slide', 'rear_notch-1', 'rear_notch1', 'front_bead'],
                   Hammer=['hammer']), irons=[],
        muzzle=(0, .058, -.211), optic=((0, .067, -.072), .65, 'Slide'),
        mount=(.088, -.118, -.30, 8, 3), grip=(-.030, .045, .01, 20, 16, -18),
        reload=dict(kind='magazine', drop=(0, -.20, .045), tilt=0, bolt=(0, 0, .030), part='Slide'), kick=(.012, 3.0)),
    'revolver': dict(
        source='revolver', credit='Mateusz Woliński, CC BY 4.0', cells=[([0, 2], 1024)],
        parts=dict(Cylinder=['cylinder', 'aw_part_r18_cylinder_part_black'], Hammer=['bolt']), irons=[],
        muzzle=(0, .031, -.254), optic=((0, .041, -.090), .72, 'Body'),
        mount=(.092, -.110, -.31, 8, 3), grip=(-.025, .045, .01, 18, 14, 16),
        reload=dict(kind='cylinder'), kick=(.014, 5.0)),
    'shotgun': dict(
        source='pump_shotgun', credit='8sianDude, CC BY 4.0', cells=[([0], 1024)],
        marks=[(136, 528, 153, 677), (138, 431, 153, 485), (564, 351, 583, 441), (605, 469, 617, 582),
               (925, 486, 944, 564)],
        parts=dict(Pump=['shotgunpomp']), irons=['rear_base', 'rear_ring', 'front_post', 'front_bead'],
        muzzle=(0, .057, -.648), optic=((0, .070, -.080), 1.5, 'Body'),
        mount=(.135, -.150, -.34, 8, 4), grip=(-.060, .075, -.02, 26, 14, -62),
        reload=dict(kind='shells', port=(0, -.004, -.150)), kick=(.024, 3.2)),
    'sniper': dict(
        source='marksman', credit='8sianDude, CC BY 4.0', cells=[([3], 1024), ([1, 0], 512), ([2], 512)],
        marks=[(692, 308, 823, 334), (702, 374, 829, 396), (700, 561, 805, 579), (638, 613, 692, 625),
               (1907, 6, 1932, 35), (1625, 52, 1643, 107)],
        parts=dict(Magazine=['magazine'], Bolt=['bolt'], Scope=['own_scope']), irons=[], stock='Bolt',
        muzzle=(0, .0415, -.840), optic=((0, .064, -.168), 1.4, 'Body'), eye=(0, .087, -.050),
        mount=(.140, -.165, -.32, 8, 4), grip=(-.030, .035, -.02, 12, 12, -20),
        reload=dict(kind='bolt', drop=(0, -.20, 0), axis=(0, .0415), travel=.075), kick=(.030, 3.4)),
}

# name: the node whose centre the eye looks through
ATTACHMENTS = {
    'suppressor': None, 'compensator': None,
    'red_dot': 'red_dot_glass', 'holo': 'holo_glass', 'prism_3x': 'prism_3x_glass',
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
    'shell_one': 'shotgun/cue_shell_load_0',
    'draw_pistol': 'pistol/cue_draw_0', 'draw_rifle': 'rifle/cue_draw_0',
}


def curve(times, *keys):
    """Values that ease between (time, value) keys and hold outside them."""
    at = np.array([k[0] for k in keys], float)
    value = np.array([np.atleast_1d(k[1]) for k in keys], float)
    out = []
    for t in times:
        i = int(np.clip(np.searchsorted(at, t, 'right') - 1, 0, len(at) - 2))
        u = np.clip((t - at[i]) / (at[i + 1] - at[i]), 0, 1)
        out.append(value[i] + (value[i + 1] - value[i]) * u * u * (3 - 2 * u))
    return np.array(out)


def rotations(angles, axis):
    named = dict(yaw=0, pitch=0, roll=0)
    return np.array([turn(**{**named, axis: float(a)}) for a in np.ravel(angles)])


def lathe(profile, center, sides=14):
    """A round solid along z from (z, radius) steps."""
    a = np.linspace(0, 2 * np.pi, sides, endpoint=False)
    ring = np.stack([np.cos(a), np.sin(a), 0 * a], 1)
    position, normal, index = [], [], []
    for (z0, r0), (z1, r1) in zip(profile, profile[1:]):
        slope = np.array([z1 - z0, r0 - r1]) / (math.hypot(z1 - z0, r0 - r1) or 1)
        n = ring * slope[0] + np.array([0, 0, slope[1]])
        start = 2 * sides * (len(position) // 2)
        position += [ring * r0 + (0, 0, z0), ring * r1 + (0, 0, z1)]
        normal += [n, n]
        for k in range(sides):
            m = (k + 1) % sides
            index += [(start + k, start + m, start + sides + m), (start + k, start + sides + m, start + sides + k)]
    return np.concatenate(position) + center, np.concatenate(normal), None, np.array(index)


def flat(material):
    base = material.get('pbrMetallicRoughness', {})
    fields = dict(pbrMetallicRoughness=dict(
        baseColorFactor=[round(v, 4) for v in base.get('baseColorFactor', (1, 1, 1, 1))[:3]] + [1],
        metallicFactor=round(base.get('metallicFactor', 1), 3), roughnessFactor=round(base.get('roughnessFactor', 1), 3)))
    if material.get('emissiveFactor') and 'emissiveTexture' not in material:
        fields['emissiveFactor'] = material['emissiveFactor']
    return fields


def pieces(model, out, names, place, painted):
    for name in names:
        for position, normal, uv, index, number in model.primitives(name):
            if number in place:
                x, w, h = place[number]
                yield position, normal, uv.clip(0, 1) * (w, h) + (x, 0), index, painted
            else:
                yield position, normal, None, index, out.material(**flat(model.doc['materials'][number]))


def plain(image, box):
    """Fills a box with a blend between the pixels on its two long sides."""
    left, top, right, bottom = box
    if right - left < bottom - top:
        return plain(image.transpose(1, 0, 2), (top, left, bottom, right))
    before, after = image[top - 3:top, left:right].mean(0), image[bottom:bottom + 3, left:right].mean(0)
    t = (np.arange(bottom - top) + .5)[:, None, None] / (bottom - top)
    image[top:bottom, left:right] = before + (after - before) * t


def refine_rifle_material(color, normal, surface):
    """Make the baked steel, stock and matte parts read distinctly under the studio light."""
    metal = np.clip((surface[..., 2] - .09) / .52, 0, 1)
    metal = metal * metal * (3 - 2 * metal)
    warm = np.clip((color[..., 0] - color[..., 2] - .025) / .10, 0, 1)
    roughness = surface[..., 1]
    matte = .46 + .24 * roughness + .07 * (1 - warm)
    steel = .19 + .30 * roughness
    surface[..., 0] = .13 + .87 * surface[..., 0] ** 1.12
    surface[..., 1] = matte * (1 - metal) + steel * metal
    surface[..., 2] = np.clip(.02 + .90 * metal, 0, 1)
    # Preserve the direction of the authored tangent-space normals, especially on the matte grips.
    detail = normal * 2 - 1
    detail[..., :2] *= (1.18 - .08 * metal)[..., None]
    normal[:] = detail / np.maximum(np.linalg.norm(detail, axis=2, keepdims=True), 1e-6) / 2 + .5


def textured(model, out, cells, marks=(), rifle=False):
    color, normal, surface, place = sheet(model, cells)
    for box in marks:
        for image in (color, normal, surface):
            plain(image, box)
    if rifle:
        refine_rifle_material(color, normal, surface)
    material = out.material(name='Paint', normalTexture=out.texture(jpeg(normal, 90)),
                            occlusionTexture=(packed := out.texture(jpeg(surface, 85))),
                            pbrMetallicRoughness=dict(baseColorTexture=out.texture(jpeg(color)),
                                                      metallicRoughnessTexture=packed))
    return place, material


def build(name, gun, folder):
    model, out = Model(folder / f'models/{gun["source"]}.glb'), Writer()
    place, painted = textured(model, out, gun['cells'], gun.get('marks', ()), rifle=name == 'rifle')
    drawn = [n['name'] for i, n in enumerate(model.doc['nodes']) if 'mesh' in n and i in model.world]
    parts = {**gun['parts'], **({'Irons': gun['irons']} if gun['irons'] else {})}
    parts = {'Body': [n for n in drawn if not any(n in p for p in parts.values())], **parts}
    nodes = {}

    def part(title, shapes, hidden=False):
        points = np.concatenate([s[0] for s in shapes])
        center = (points.min(0) + points.max(0)) / 2
        shapes = [(s[0] - center, *s[1:]) for s in shapes]
        nodes[title] = (out.node(name=title, mesh=out.mesh(shapes), translation=center.round(5).tolist(),
                                 **(dict(scale=[0, 0, 0]) if hidden else {})), center, hidden)

    shapes = {title: list(pieces(model, out, names, place, painted)) for title, names in parts.items()}
    steel = dict(pbrMetallicRoughness=dict(baseColorFactor=[.55, .55, .57, 1], metallicFactor=1, roughnessFactor=.28))
    if 'stock' in gun:
        # The source cut this part out with a box that also caught some of the green stock. Give that back to the body.
        color = np.asarray(model.image(model.doc['materials'][gun['cells'][0][0][0]]['pbrMetallicRoughness']['baseColorTexture']), float)
        kept = []
        for (position, normal, uv, index, material), (_, _, raw, _, _) in zip(
                shapes[gun['stock']], [p for n in parts[gun['stock']] for p in model.primitives(n)]):
            at = (raw[index].mean(1) * color.shape[0]).astype(int).clip(0, color.shape[0] - 1)
            red_, green, blue = color[at[:, 1], at[:, 0]].T
            stock = green > 1.25 * blue
            shapes['Body'].append((position, normal, uv, index[stock], material))
            kept.append((position, normal, uv, index[~stock], material))
        axis = (*gun['reload']['axis'], 0)
        shapes[gun['stock']] = kept + [(*lathe([(-.20, 0), (-.20, .0075), (-.09, .0075)], axis, 16), out.material(**steel))]
    for title, group in shapes.items():
        part(title, group)
    brass = dict(pbrMetallicRoughness=dict(baseColorFactor=[.80, .55, .22, 1], metallicFactor=1, roughnessFactor=.32))
    red = dict(pbrMetallicRoughness=dict(baseColorFactor=[.55, .03, .02, 1], metallicFactor=0, roughnessFactor=.5))
    copper = dict(pbrMetallicRoughness=dict(baseColorFactor=[.72, .33, .17, 1], metallicFactor=1, roughnessFactor=.35))
    kind = gun['reload']['kind']
    if kind == 'shells':
        port = np.array(gun['reload']['port'])
        part('Shell', [(*lathe([(-.034, 0), (-.034, .0095), (.018, .0095)], port), out.material(**red)),
                       (*lathe([(.018, .0098), (.034, .0098), (.034, 0)], port), out.material(**brass))], hidden=True)
    if kind == 'cylinder':
        middle = nodes['Cylinder'][1]
        ring = [middle + (.0105 * math.cos(a), .0105 * math.sin(a), 0) for a in np.arange(6) * math.pi / 3]
        part('Rounds', [(*lathe(p, c, 10), out.material(**m)) for c in ring for p, m in (
            ([(-.012, .0042), (.021, .0042), (.021, .0052), (.0235, .0052), (.0235, 0)], brass),
            ([(-.021, 0), (-.018, .003), (-.012, .0041)], copper))], hidden=True)

    def anchor(title, carrier, position, size=1):
        node = out.node(name=title, translation=(np.array(position) - nodes[carrier][1]).round(5).tolist(),
                        scale=[size] * 3)
        out.doc['nodes'][nodes[carrier][0]].setdefault('children', []).append(node)

    anchor('Muzzle', 'Body', gun['muzzle'])
    position, size, carrier = gun['optic']
    anchor('Optic', carrier, position, size)
    anchor('Eye', 'Body', gun.get('eye') or model.point('sight_rear'))
    pivot = out.node(name='Pivot', children=[n for n, _, _ in nodes.values()])
    x, y, z, yaw, pitch = gun['mount']
    mount = out.node(name='Mount', children=[pivot], translation=[x, y, z], rotation=turn(yaw, pitch).tolist())

    # Idle moves the whole gun slightly and returns every part to rest, which also cancels an interrupted clip.
    still = [(mount, 'translation', [(x, y, z), (x, y + .0025, z), (x, y, z)]),
             (pivot, 'translation', [(0, 0, 0)] * 3), (pivot, 'rotation', [(0, 0, 0, 1)] * 3)]
    for title, (node, center, hidden) in nodes.items():
        if title not in ('Body', 'Irons', 'Scope'):
            still += [(node, 'translation', [center] * 3), (node, 'rotation', [(0, 0, 0, 1)] * 3),
                      (node, 'scale', [(0, 0, 0) if hidden else (1, 1, 1)] * 3)]
    out.clip('Idle', [0, 1, 2], still)

    def moved(title, offsets, turns=None, about=None):
        """Channels for a part. A turn may pivot around a point other than the part's centre."""
        node, center, _ = nodes[title]
        offsets = center + np.array(offsets)
        channels = []
        if turns is not None:
            if about is not None:
                arm = center - np.array(about)
                offsets = offsets - arm + np.array([matrix(q) @ arm for q in turns])
            channels.append((node, 'rotation', turns))
        return channels + [(node, 'translation', offsets)]

    def shown(title, times, *windows):
        return nodes[title][0], 'scale', [(1, 1, 1) if any(a <= t < b for a, b in windows) else (0, 0, 0) for t in times]

    # Fire: a short push toward the player and a lift, with the action cycling once.
    t = np.linspace(0, FIRE, 12)
    back, lift = gun['kick']
    push = curve(t, (0, 0), (.035, 1), (.11, .25), (FIRE, 0))
    fire = [(pivot, 'translation', push * (0, back * .18, back)), (pivot, 'rotation', rotations(push * lift, 'pitch'))]
    cycle = curve(t, (0, 0), (.045, 1), (.13, 0), (FIRE, 0))
    reload = gun['reload']
    if kind == 'magazine':
        fire += moved(reload.get('part', 'Bolt'), cycle * reload['bolt'])
    if kind == 'shells':
        fire += moved('Pump', cycle * (0, 0, .070))
    if kind == 'cylinder':
        fire += moved('Cylinder', cycle * 0, rotations(curve(t, (0, 0), (.12, 60), (FIRE, 60)), 'roll'))
    if 'Hammer' in nodes:
        fire += moved('Hammer', cycle * 0, rotations(cycle * -28, 'pitch'))
    out.clip('Fire', t, fire)

    t = np.round(np.arange(0, RELOAD + 1e-6, 1 / 30), 4)
    lifted = curve(t, (.04, 0), (.30, 1), (1.72, 1), (RELOAD, 0))
    g = np.array(gun['grip'], float)
    bumps = sum(curve(t, (a, 0), (a + .05, 1), (a + .17, 0)) for a in ((1.12, 1.60) if kind != 'shells' else (.46, .80, 1.14)))
    clip = [(pivot, 'translation', lifted * g[:3] + bumps * (0, .006, .003)),
            (pivot, 'rotation', np.array([turn(*(g[3:] * float(h) + (0, 1.6 * float(b), 0))) for h, b in zip(lifted[:, 0], bumps[:, 0])]))]
    if kind in ('magazine', 'bolt'):
        drop = curve(t, (.24, 0), (.56, 1), (.78, 1), (1.14, 0)) ** 1.15
        tilt = curve(t, (.22, 0), (.42, 1), (.96, 1), (1.14, 0)) * reload.get('tilt', 0)
        node, center, _ = nodes['Magazine']
        top = center + (0, .05, -.03)
        clip += moved('Magazine', drop * reload['drop'], rotations(tilt, 'pitch'), top)
        clip.append(shown('Magazine', t, (0, .58), (.76, 9)))
    if kind == 'magazine':
        clip += moved(reload.get('part', 'Bolt'), curve(t, (1.36, 0), (1.47, 1), (1.56, 1), (1.62, 0)) * reload['bolt'])
    if kind == 'bolt':
        axis = np.array([*reload['axis'], 0])
        lift = curve(t, (.10, 0), (.20, 62), (1.50, 62), (1.62, 0))
        pull = curve(t, (.18, 0), (.32, 1), (1.30, 1), (1.46, 0))
        clip += moved('Bolt', pull * (0, 0, reload['travel']), rotations(lift, 'roll'), axis + nodes['Bolt'][1] * (0, 0, 1))
    if kind == 'shells':
        offset, visible = np.zeros((len(t), 3)), []
        for start in (.30, .64, .98):
            on = (t >= start - 1e-6) & (t < start + .30)
            offset[on] = curve(t, (start, (.03, -.16, .05)), (start + .20, (0, -.012, .02)), (start + .29, (0, .012, -.05)))[on]
            visible.append((start, start + .28))
        clip += moved('Shell', offset) + [shown('Shell', t, *visible)]
        clip += moved('Pump', curve(t, (1.38, 0), (1.48, 1), (1.56, 1), (1.66, 0)) * (0, 0, .075))
    if kind == 'cylinder':
        swing = curve(t, (.22, 0), (.38, 1), (1.46, 1), (1.60, 0)) * (-.036, -.010, 0)
        clip += moved('Cylinder', swing, rotations(curve(t, (.22, 0), (.60, 90), (1.46, 90), (1.62, 360)), 'roll'))
        enter = curve(t, (.70, (.0, .03, .13)), (.98, (0, 0, .05)), (1.10, (0, 0, 0)))
        clip += moved('Rounds', swing + enter) + [shown('Rounds', t, (.70, 1.60))]
    out.clip('Reload', t, clip)

    darken(out, gun.get('tone', 1))
    target = MAIN / f'assets/guns/{name}.glb'
    out.save(target, mount, gun['credit'])
    print(f'{target.name}: {sum(out.doc["accessors"][p["indices"]]["count"] for m in out.doc["meshes"] for p in m["primitives"]) // 3} '
          f'triangles, {target.stat().st_size // 1024} KB')


def darken(out, tone):
    """Darkens the textured surface. The app takes this tone away again when it paints a skin."""
    for material in out.doc['materials']:
        if material.get('name') == 'Paint' and tone != 1:
            material['pbrMetallicRoughness']['baseColorFactor'] = [tone, tone, tone, 1]


def attachment(name, glass, folder):
    model, out = Model(folder / f'attachments/{name}.glb'), Writer()
    names = [m['name'] for m in model.doc['materials']]
    main = next(i for i, m in enumerate(model.doc['materials'])
                if 'baseColorTexture' in m.get('pbrMetallicRoughness', {}))
    place, painted = textured(model, out, [([main], 512)])
    lens = dict(pbrMetallicRoughness=dict(baseColorFactor=[.015, .04, .06, 1], metallicFactor=.2, roughnessFactor=.06))
    shapes = []
    for i in model.world:
        if 'mesh' not in model.doc['nodes'][i]:
            continue
        for piece, (*_, number) in zip(pieces(model, out, [model.doc['nodes'][i]['name']], place, painted),
                                       model.primitives(model.doc['nodes'][i]['name'])):
            if names[number] == 'lens_glass':
                # The open sights stay clear. The 3x sight's lens is dark until the scope view replaces it.
                if name != 'prism_3x':
                    continue
                piece = (*piece[:4], out.material(**lens))
            shapes.append(piece)
    children = [out.node(name='Part', mesh=out.mesh(shapes))]
    if glass:
        points = np.concatenate([p[0] for p in model.primitives(glass)])
        children.append(out.node(name='Eye', translation=((points.min(0) + points.max(0)) / 2).round(5).tolist()))
    root = out.node(name='Attachment', children=children)
    darken(out, .20)  # The sources are bare steel. Black parts suit every gun and skin.
    target = MAIN / f'assets/attachments/{name}.glb'
    out.save(target, root, 'fc-weapons, CC0 1.0')
    print(f'{target.name}: {target.stat().st_size // 1024} KB')


def sounds(folder):
    import soundfile
    root, raw = folder / 'sounds', MAIN / 'res/raw'
    for name, path in CUES.items():
        shutil.copyfile(root / f'{path}.ogg', raw / f'{name}.ogg')

    def mixed(gun, length, *layers):
        mix, rate = None, None
        for layer, gain in layers:
            wave, rate = soundfile.read(root / gun / f'{layer}.ogg', always_2d=True)
            mix = np.zeros(int(rate * length)) if mix is None else mix
            wave = wave.mean(1)[:len(mix)]
            mix[:len(wave)] += wave * gain
        fade = int(rate * length * .4)
        mix[-fade:] *= np.linspace(1, 0, fade) ** 2
        return mix, rate

    def write(name, mix, rate, peak):
        # One mixed file per shot keeps rapid fire within SoundPool's stream limit.
        soundfile.write(raw / f'fire_{name}.ogg', (mix * (peak / np.abs(mix).max())).astype('f4'), rate,
                        format='OGG', subtype='VORBIS')

    for name in ('smg', 'pistol', 'revolver', 'rifle', 'shotgun', 'sniper'):
        write(name, *mixed(name, .55, ('attack_0', 1), ('body_0', 1), ('tail_outdoor_0', .7)), .89)
    # A silencer removes the crack: keep the low part of a pistol shot and the sound of its slide.
    shot, rate = mixed('pistol', .30, ('attack_0', .8), ('body_0', 1))
    spectrum, pitch = np.fft.rfft(shot), np.fft.rfftfreq(len(shot), 1 / rate)
    shot = np.fft.irfft(spectrum / (1 + (pitch / 1100) ** 4), len(shot))
    shot /= np.abs(shot).max()
    slide, _ = soundfile.read(root / 'handling/pistol/cue_rack_fwd_0.ogg', always_2d=True)
    slide = slide.mean(1)[:len(shot) // 2]
    shot[len(shot) // 8:len(shot) // 8 + len(slide)] += slide * .30 / np.abs(slide).max()
    write('silenced', shot, rate, .55)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--source', type=Path, required=True, help="fc-weapons' addons/fc_weapons/assets folder")
    parser.add_argument('--only', nargs='*', help='names of guns and attachments')
    parser.add_argument('--sounds', action='store_true', help='also rebuild the sounds')
    args = parser.parse_args()
    for path, digest in SOURCES.items():
        if hashlib.sha256((args.source / path).read_bytes()).hexdigest() != digest:
            raise SystemExit(f'{path} differs from fc-weapons {COMMIT}')
    for gun_name, spec in GUNS.items():
        if not args.only or gun_name in args.only:
            build(gun_name, spec, args.source)
    for part_name, view in ATTACHMENTS.items():
        if not args.only or part_name in args.only:
            attachment(part_name, view, args.source)
    if args.sounds:
        sounds(args.source)
