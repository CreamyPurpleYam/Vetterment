"""Run in headless Blender. Bake one untextured GLB for the Android body viewer."""

import argparse
import json
from pathlib import Path
import struct
import sys

import bpy
from mathutils import Vector


def viewer_compatible(path):
    with path.open("rb") as stream:
        magic, version, _, json_length, json_type = struct.unpack("<IIIII", stream.read(20))
        if (magic, version, json_type) != (0x46546C67, 2, 0x4E4F534A):
            return False
        document = json.loads(stream.read(json_length))
    nodes = document["nodes"]
    meshes = document["meshes"]
    primitives = meshes[0]["primitives"]
    if len(nodes) != 1 or len(meshes) != 1 or len(primitives) != 1:
        return False
    if any(key in nodes[0] for key in ("matrix", "translation", "rotation", "scale", "skin", "children")):
        return False
    primitive = primitives[0]
    accessors = document["accessors"]
    position = accessors[primitive["attributes"]["POSITION"]]
    index = accessors[primitive["indices"]]
    return (
        "NORMAL" in primitive["attributes"]
        and position["count"] <= 65_536
        and index["componentType"] == 5123
        and path.stat().st_size <= 20 * 1024 * 1024
    )


def render_thumbnail(body, output):
    scene = bpy.context.scene
    corners = [body.matrix_world @ Vector(corner) for corner in body.bound_box]
    center = sum(corners, Vector()) / len(corners)
    radius = max((corner - center).length for corner in corners)
    # Frame the side of a standing quadruped along its shorter horizontal axis.
    extent = [max(c[i] for c in corners) - min(c[i] for c in corners) for i in range(2)]
    direction = Vector((1, 0, 0) if extent[0] < extent[1] else (0, -1, 0))
    bpy.ops.object.camera_add(location=center + direction * radius * 4)
    camera = bpy.context.object
    camera.rotation_euler = (center - camera.location).to_track_quat("-Z", "Y").to_euler()
    camera.data.type = "ORTHO"
    camera.data.ortho_scale = radius * 2.25
    camera.data.clip_end = radius * 20
    scene.camera = camera
    scene.render.engine = "BLENDER_WORKBENCH"
    shading = scene.display.shading
    shading.light = "STUDIO"
    shading.color_type = "SINGLE"
    shading.single_color = (0.57, 0.63, 0.58)
    shading.background_type = "WORLD"
    scene.world.color = (0.72, 0.72, 0.72)
    scene.render.film_transparent = False
    scene.render.resolution_x = scene.render.resolution_y = 384
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = "PNG"
    scene.render.filepath = str(output.resolve())
    bpy.ops.render.render(write_still=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("model", type=Path)
    parser.add_argument("output", type=Path, nargs="?")
    parser.add_argument("--thumbnail", type=Path)
    parser.add_argument("--preview-only", action="store_true")
    args = parser.parse_args(sys.argv[sys.argv.index("--") + 1:])
    if not args.preview_only and (not args.output or args.output.suffix.lower() != ".glb" or args.output.exists()):
        parser.error("Choose a new GLB output path.")
    if args.preview_only and not args.thumbnail:
        parser.error("Provide a PNG thumbnail path.")
    if args.thumbnail and (args.thumbnail.suffix.lower() != ".png" or args.thumbnail.exists()):
        parser.error("Choose a new PNG thumbnail path.")

    bpy.ops.object.select_all(action="SELECT")
    bpy.ops.object.delete()
    suffix = args.model.suffix.lower()
    if suffix == ".fbx":
        bpy.ops.import_scene.fbx(filepath=str(args.model))
    elif suffix in {".glb", ".gltf"}:
        bpy.ops.import_scene.gltf(filepath=str(args.model))
    else:
        parser.error("Use an FBX or glTF model export.")

    bpy.ops.object.select_all(action="DESELECT")
    meshes = [item for item in bpy.context.scene.objects if item.type == "MESH"]
    if not meshes:
        parser.error("The input model contains no mesh.")
    for mesh in meshes:
        mesh.select_set(True)
    bpy.context.view_layer.objects.active = meshes[0]
    bpy.ops.object.parent_clear(type="CLEAR_KEEP_TRANSFORM")
    if len(meshes) > 1:
        bpy.ops.object.join()
    bpy.ops.object.transform_apply(location=True, rotation=True, scale=True)
    body = bpy.context.view_layer.objects.active
    if args.preview_only:
        render_thumbnail(body, args.thumbnail)
        return
    # One material-free primitive keeps the export compatible with the tested viewer.
    body.data.materials.clear()
    body.vertex_groups.clear()
    bpy.ops.export_scene.gltf(
        filepath=str(args.output), export_format="GLB", use_selection=True,
        export_materials="NONE", export_texcoords=False, export_animations=False,
        export_skins=False, export_morph=False,
    )
    if not viewer_compatible(args.output):
        args.output.unlink()
        modifier = body.modifiers.new("Fit Android index limit", "DECIMATE")
        modifier.ratio = min(0.5, 17_000 / max(1, len(body.data.polygons)))
        bpy.ops.object.modifier_apply(modifier=modifier.name)
        bpy.ops.export_scene.gltf(
            filepath=str(args.output), export_format="GLB", use_selection=True,
            export_materials="NONE", export_texcoords=False, export_animations=False,
            export_skins=False, export_morph=False,
        )
        if not viewer_compatible(args.output):
            args.output.unlink()
            raise RuntimeError("The exported mesh is still incompatible with the Android viewer.")
    if args.thumbnail:
        render_thumbnail(body, args.thumbnail)
    print(f"Saved Android body model: {args.output}")


if __name__ == "__main__":
    main()
