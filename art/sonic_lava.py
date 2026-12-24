"""Blender 5.2: blender --background --factory-startup --python art/sonic_lava.py

Bake achromatic wax with broad, rounded shoulders and room for the live mesh
to bend. Each plate fills a 2.36-unit square; the liquid's nominal radius is 1.
"""
from math import cos, sin, pi
from pathlib import Path

import bpy
from mathutils import Vector

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'app/src/main/res/drawable-nodpi'


def link(scene, name, data, position=(0, 0, 0)):
    obj = bpy.data.objects.new(name, data)
    scene.collection.objects.link(obj)
    obj.location = position
    return obj


def studio():
    scene = bpy.data.scenes.new('Sonic Lava • glossy wax plates')
    try:
        scene.render.engine = 'CYCLES'
    except TypeError as error:
        raise RuntimeError('Cycles is required for the bake') from error
    scene.cycles.device = 'CPU'
    scene.cycles.samples = 44
    scene.cycles.use_denoising = True
    scene.cycles.max_bounces = 2
    scene.cycles.seed = 711
    scene.render.film_transparent = True
    scene.render.resolution_percentage = 100
    image = scene.render.image_settings
    image.file_format = 'WEBP'
    image.color_mode = 'RGBA'
    image.quality = 94
    scene.world = bpy.data.worlds.new('Low ambient')
    scene.world.color = (.09, .09, .09)
    scene.camera = link(scene, 'Orthographic plate', bpy.data.cameras.new('Plate'), (0, 0, 5))
    scene.camera.data.type = 'ORTHO'
    scene.camera.data.ortho_scale = 2.36
    for name, pos, watts, width, height in (
        ('Key strip', (-2.8, 3.0, 3.8), 390, .75, 2.5),
        ('Rim strip', (3.0, .6, 2.4), 208, .58, 2.75),
        ('Bounce strip', (-1.6, -2.6, 2.0), 85, 1.4, .58),
        ('Wide fill', (.1, 1.7, 4.7), 45, 5, 5),
    ):
        light = bpy.data.lights.new(name, 'AREA')
        light.energy = watts
        light.shape = 'RECTANGLE'
        light.size = width
        light.size_y = height
        link(scene, name, light, pos).rotation_euler = (-Vector(pos)).to_track_quat('-Z', 'Y').to_euler()
    mat = bpy.data.materials.new('Wax • polished surface')
    mat.use_nodes = True
    wax = next(n for n in mat.node_tree.nodes if n.type == 'BSDF_PRINCIPLED')
    for key, value in {'Base Color': (.20, .20, .20, 1), 'Roughness': .15, 'IOR': 1.47,
                       'Specular IOR Level': .58, 'Coat Weight': .72, 'Coat Roughness': .105,
                       'Subsurface Weight': .08, 'Subsurface Scale': .13}.items():
        wax.inputs[key].default_value = value
    return scene, mat


def form(scene, mat, name, phase, shoulder, bend):
    # The sloping shoulders curl into a soft lobe, not a sharp teardrop.
    vertices, faces = [], []
    rings, steps = 56, 112
    for i in range(1, rings):
        t = i * pi / rings
        for j in range(steps):
            u = j * 2 * pi / steps
            x, y, z = sin(t) * cos(u), sin(t) * sin(u), cos(t)
            r = 1 + shoulder * (sin(3*u + phase) * sin(t)**3
                                + .37 * sin(2*x - 3*y + z + phase))
            vertices.append((r*x + bend*y*y, r*y, r*z*.8))
    north = len(vertices)
    for z in (1, -1):
        radius = 1 + shoulder * .37 * sin(z + phase)
        vertices.append((0, 0, .8 * z * radius))
    for j in range(steps):
        k = (j + 1) % steps
        faces.append((north, j, k))
        for i in range(rings - 2):
            a = i * steps
            faces.append((a+j, a+steps+j, a+steps+k, a+k))
        a = north - steps
        faces.append((north+1, a+k, a+j))
    mesh = bpy.data.meshes.new(name)
    mesh.from_pydata(vertices, [], faces)
    mesh.polygons.foreach_set('use_smooth', [True] * len(faces))
    mesh.materials.append(mat)
    mesh.update()
    return link(scene, name, mesh)


def bake():
    OUT.mkdir(parents=True, exist_ok=True)
    scene, mat = studio()
    for name, phase, shoulder, bend, resolution in (
        ('lava_bank', 1.25, .038, -.15, 448),
        ('lava_pocket', 3.5, .048, .17, 432),
        ('lava_bead', 2.8, .045, -.07, 144),
        ('lava_core', .1, .027, .022, 576),
    ):
        obj = form(scene, mat, name, phase, shoulder, bend)
        scene.render.resolution_x = scene.render.resolution_y = resolution
        scene.render.filepath = str(OUT / (name + '.webp'))
        bpy.ops.render.render(scene=scene.name, write_still=True)
        if name != 'lava_core':
            obj.hide_render = True
            obj.hide_viewport = True
    if bpy.context.window:
        bpy.context.window.scene = scene
    # Export just this scene, never the artist's unrelated scenes or objects.
    bpy.data.libraries.write(str(ROOT / 'art/sonic_lava.blend'), {scene}, compress=True)


if __name__ == '__main__':
    bake()
