import sys
from math import cos, sin, tau
from pathlib import Path

import bpy
from mathutils import Vector


def link(scene, name, data, location=(0, 0, 0)):
    obj = bpy.data.objects.new(name, data)
    scene.collection.objects.link(obj)
    obj.location = location
    return obj


def bake(output):
    output.mkdir(parents=True, exist_ok=True)
    scene = bpy.data.scenes.new('Black lava rear light')
    scene.render.engine = 'CYCLES'
    scene.cycles.samples = 10
    scene.cycles.use_denoising = True
    scene.cycles.max_bounces = 2
    scene.cycles.seed = 713
    scene.render.resolution_x = 360
    scene.render.resolution_y = 780
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = 'PNG'
    scene.render.image_settings.color_mode = 'RGB'
    scene.view_settings.view_transform = 'AgX'

    scene.world = bpy.data.worlds.new('Almost black')
    scene.world.use_nodes = True
    ambient = next(n for n in scene.world.node_tree.nodes if n.type == 'BACKGROUND')
    ambient.inputs[0].default_value = (.008, .008, .008, 1)
    ambient.inputs[1].default_value = .35
    camera = bpy.data.cameras.new('Portrait')
    camera.type = 'ORTHO'
    camera.sensor_fit = 'VERTICAL'
    camera.ortho_scale = 10.4
    scene.camera = link(scene, 'Portrait', camera, (0, 0, 9))

    light = bpy.data.lights.new('Single light behind the liquid', 'AREA')
    light.shape = 'DISK'
    light.size = 3.45
    light.energy = 45
    bulb = link(scene, 'Single light behind the liquid', light, (.58, 2.45, -2.0))
    bulb.rotation_euler = (Vector((.35, 2.35, 0)) - bulb.location).to_track_quat('-Z', 'Y').to_euler()

    steps = 64
    stride = steps + 1
    grid = [(-3.3 + 6.6*i/steps, -6.3 + 12.6*j/steps) for j in range(stride) for i in range(stride)]
    mesh = bpy.data.meshes.new('Oversize continuous lava surface')
    mesh.from_pydata([(x, y, 0) for x, y in grid], [], [
        (j*stride+i, j*stride+i+1, (j+1)*stride+i+1, (j+1)*stride+i)
        for j in range(steps) for i in range(steps)
    ])
    mesh.polygons.foreach_set('use_smooth', [True] * len(mesh.polygons))
    density = mesh.attributes.new('Transmission', 'FLOAT', 'POINT')
    body = link(scene, 'Oversize black lava', mesh)

    wax = bpy.data.materials.new('Dense black translucent liquid')
    wax.use_nodes = True
    tree = wax.node_tree
    surface = next(n for n in tree.nodes if n.type == 'BSDF_PRINCIPLED')
    surface.inputs['Base Color'].default_value = (.007, .007, .007, 1)
    surface.inputs['Roughness'].default_value = .28
    translucent = tree.nodes.new('ShaderNodeBsdfTranslucent')
    translucent.inputs['Color'].default_value = (.18, .18, .18, 1)
    thickness = tree.nodes.new('ShaderNodeAttribute')
    thickness.attribute_name = density.name
    mix = tree.nodes.new('ShaderNodeMixShader')
    tree.links.new(thickness.outputs['Fac'], mix.inputs[0])
    tree.links.new(surface.outputs[0], mix.inputs[1])
    tree.links.new(translucent.outputs[0], mix.inputs[2])
    tree.links.new(mix.outputs[0], next(n for n in tree.nodes if n.type == 'OUTPUT_MATERIAL').inputs['Surface'])
    body.data.materials.append(wax)

    for index in range(6):
        phase = tau * index / 6
        coords, transmission = [], []
        for x, y in grid:
            wave = .59*sin(.82*y + .85*x + .18*sin(1.74*x) + phase)
            wave += .26*cos(1.38*x - .56*y - phase) + .15*sin(.42*y - .78*x + 2*phase)
            coords.extend((x, y, .36*wave))
            transmission.append(.31 + .21*wave)
        mesh.vertices.foreach_set('co', coords)
        density.data.foreach_set('value', transmission)
        mesh.update()
        scene.render.filepath = str(output / f'black-lava-{index}.png')
        bpy.ops.render.render(scene=scene.name, write_still=True)


if __name__ == '__main__':
    bake(Path(sys.argv[sys.argv.index('--') + 1]))
