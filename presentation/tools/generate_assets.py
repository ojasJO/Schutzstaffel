"""Build the original viewport model and synthesized UI sounds with Blender 4.5.3."""

from array import array
import math
from pathlib import Path
import sys
import wave


OUTPUT = Path(__file__).resolve().parents[1] / "src/main/assets/presentation"


def material(name, color, metal=0.0, emission=0.0):
    import bpy

    result = bpy.data.materials.new(name)
    result.diffuse_color = (*color, 1.0)
    result.use_nodes = True
    shader = result.node_tree.nodes.get("Principled BSDF")
    shader.inputs["Base Color"].default_value = (*color, 1.0)
    shader.inputs["Metallic"].default_value = metal
    shader.inputs["Roughness"].default_value = 0.42
    shader.inputs["Emission Color"].default_value = (*color, 1.0)
    shader.inputs["Emission Strength"].default_value = emission
    return result


def rounded_block(parent, name, center, dimensions, finish, bevel):
    import bpy

    bpy.ops.mesh.primitive_cube_add(size=1)
    piece = bpy.context.object
    piece.name = name
    piece.parent = parent
    piece.location = center
    piece.scale = dimensions
    bpy.ops.object.transform_apply(location=False, rotation=False, scale=True)
    rounded = piece.modifiers.new("Edge softening", "BEVEL")
    rounded.width = bevel
    rounded.segments = 2
    piece.modifiers.new("Stable normals", "WEIGHTED_NORMAL")
    piece.data.materials.append(finish)


def clip(root, name, poses):
    animation = root.animation_data_create()
    for frame, advance, lift, tilt in poses:
        root.location = (0.03, 1.4 + advance, -0.46 + lift)
        root.rotation_euler = (math.radians(tilt), 0, 0)
        root.keyframe_insert(data_path="location", frame=frame)
        root.keyframe_insert(data_path="rotation_euler", frame=frame)
    action = animation.action
    action.name = name
    animation.action = None
    track = animation.nla_tracks.new()
    track.name = name
    track.strips.new(name, 0, action)


def build_model():
    import bpy

    bpy.ops.wm.read_factory_settings(use_empty=True)
    scene = bpy.context.scene
    scene.render.fps = 30
    scene.frame_start = 0
    scene.frame_end = 60
    root = bpy.data.objects.new("Viewport rig", None)
    scene.collection.objects.link(root)

    graphite = material("Graphite shell", (0.11, 0.16, 0.18), 0.15, 0.12)
    clay = material("Warm ceramic", (0.58, 0.24, 0.10), 0.10, 0.17)
    mint = material("Mint indicator", (0.16, 0.79, 0.54), 0.05, 1.1)
    rubber = material("Grip material", (0.08, 0.10, 0.10), 0.0, 0.10)
    rounded_block(root, "Soft housing", (0, 0.02, 0.0), (0.23, 0.38, 0.13), graphite, 0.026)
    rounded_block(root, "Ceramic cap", (0, 0.16, 0.025), (0.19, 0.21, 0.11), clay, 0.026)
    rounded_block(root, "Upper ridge", (0, -0.045, 0.064), (0.116, 0.205, 0.044), graphite, 0.014)
    rounded_block(root, "Grip", (0.008, -0.12, -0.10), (0.133, 0.15, 0.17), rubber, 0.022)
    for side in (-1, 1):
        rounded_block(root, f"Side panel {side}", (side * 0.106, -0.03, 0.015), (0.042, 0.18, 0.077), clay, 0.013)
        rounded_block(root, f"Status strip {side}", (side * 0.05, -0.034, 0.088), (0.018, 0.12, 0.012), mint, 0.005)

    clip(root, "idle", [(0, 0, 0, 0), (30, 0, 0.009, 0.8), (60, 0, 0, 0)])
    clip(root, "fire", [(0, 0, 0, 0), (2, -0.045, 0.014, 6), (6, 0, 0, 0)])
    clip(root, "reload", [(0, 0, 0, 0), (17, 0.05, -0.16, -20), (40, 0.05, -0.16, -16), (60, 0, 0, 0)])
    scene.frame_set(0)

    bpy.ops.export_scene.gltf(
        filepath=str(OUTPUT / "viewport.glb"),
        export_format="GLB",
        export_animation_mode="NLA_TRACKS",
        export_frame_range=False,
        export_cameras=False,
        export_lights=False,
    )


def build_sound(name, duration, start_hz, end_hz):
    rate = 22_050
    length = int(duration * rate)
    audio = array("h")
    phase = 0.0
    for index in range(length):
        progress = index / length
        frequency = start_hz + (end_hz - start_hz) * progress
        phase += 2 * math.pi * frequency / rate
        envelope = min(index / 80.0, 1.0) * (1.0 - progress) ** 2
        tone = math.sin(phase) + 0.18 * math.sin(phase * 2.7)
        audio.append(int(8_000 * envelope * tone))
    if sys.byteorder != "little":
        audio.byteswap()
    with wave.open(str(OUTPUT / f"{name}.wav"), "wb") as file:
        file.setparams((1, 2, rate, len(audio), "NONE", "not compressed"))
        file.writeframes(audio.tobytes())


if __name__ == "__main__":
    OUTPUT.mkdir(parents=True, exist_ok=True)
    build_sound("fire", 0.10, 480, 160)
    build_sound("reload", 0.14, 320, 600)
    build_sound("damage", 0.16, 185, 92)
    build_model()
