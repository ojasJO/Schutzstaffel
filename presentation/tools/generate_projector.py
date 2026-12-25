"""Regenerate the original unlit low-poly projector and feedback samples with Python 3."""
import json
import math
import pathlib
import random
import struct
import wave

root = pathlib.Path(__file__).resolve().parents[1] / 'src/main'
(root / 'assets/guns').mkdir(parents=True, exist_ok=True)
(root / 'res/raw').mkdir(parents=True, exist_ok=True)
rng = random.Random(4)
for name, duration, start, slope in [
    ('pulse', .115, 960, -3750), ('confirm', .085, 1280, 1800),
    ('impact', .18, 180, -330), ('slide', .30, 420, 600)]:
    with wave.open(str(root / 'res/raw' / (name+'.wav')), 'wb') as wav:
        wav.setparams((1, 2, 24000, 0, 'NONE', ''))
        for i in range(int(24000*duration)):
            t = i/24000
            a = min(1, i/65) * (1-t/duration)**2
            noise = rng.uniform(-1, 1)
            sample = math.sin(math.tau*t*(start+slope*t))
            if name == 'slide':
                sample = noise * (.3 + .7*math.cos(t*30)**8)
            if name in ('pulse', 'impact'):
                sample += noise*.35
            wav.writeframesraw(struct.pack('<h', int(sample*a*20000)))

data = bytearray()
views, access, nodes, meshes, animations = [], [], [], [], []
def buffer(values, n, vertices=False):
    offset = len(data)
    data.extend(struct.pack('<%df' % len(values), *values))
    views.append(dict(buffer=0, byteOffset=offset, byteLength=len(data)-offset))
    a = dict(bufferView=len(views)-1, componentType=5126, count=len(values)//n,
             type={1:'SCALAR',3:'VEC3',4:'VEC4'}[n])
    if vertices:
        a.update(min=[min(values[i::n]) for i in range(n)], max=[max(values[i::n]) for i in range(n)])
    access.append(a)
    return len(access)-1

# A beveled rectangular extrusion along the optical axis.
def body(name, parts):
    pos, colors = [], []
    for x,y,z,w,h,d,color in parts:
        b = min(w,h)*.2
        ring = [(-w+b,-h),(w-b,-h),(w,-h+b),(w,h-b),(w-b,h),(-w+b,h),(-w,h-b),(-w,-h+b)]
        rgb = [((color>>k & 255)/255)**2.2 for k in (16,8,0)]
        def triangle(vs, light):
            for u,v,depth in vs:
                pos.extend((x+u,y+v,z+depth))
                colors.extend([min(1,c*light) for c in rgb]+[1])
        for i,(u,v) in enumerate(ring):
            un,vn = ring[(i+1)%8]
            a,c = (u,v,d),(un,vn,d)
            e,f = (u,v,-d),(un,vn,-d)
            light = [.22,.38,.54,.86,1,.85,.63,.34][i]
            triangle([a,e,f], light)
            triangle([a,f,c], light)
            triangle([(0,0,d),a,c], .75)
            triangle([(0,0,-d),f,e], .48)
    meshes.append(dict(primitives=[dict(attributes=dict(POSITION=buffer(pos,3,True),
                       COLOR_0=buffer(colors,4)),material=0)]))
    nodes.append(dict(name=name, mesh=len(meshes)-1))

shell, graphite, glow, edge, orange = 0xcadbdc,0x23343d,0xd5ff55,0x557383,0xff7548
body('Housing', [
    (0,0,0,.092,.108,.32,graphite),(0,.025,.01,.105,.077,.25,shell),
    (0,-.03,-.32,.071,.068,.16,edge),(0,-.03,-.49,.08,.08,.024,graphite),
    (0,-.03,-.466,.081,.081,.006,glow),(0,-.02,.312,.087,.09,.03,edge),
    (0,-.02,.345,.075,.075,.004,graphite),(0,.107,.00,.044,.014,.22,graphite),
    (0,.125,.00,.008,.004,.20,glow),(0,.14,.17,.064,.012,.04,edge),
    (-.05,.163,.17,.014,.022,.028,graphite),(.05,.163,.17,.014,.022,.028,graphite),
    (0,.17,-.215,.012,.034,.018,orange),(0,-.20,.16,.056,.13,.066,graphite),
    (0,-.015,.353,.052,.025,.002,glow)] +
    [(-.106,.033,.12-.041*i,.005,.037,.011,graphite) for i in range(7)] +
    [(0,.115,-.16+.034*i,.053,.007,.006,edge) for i in range(8)])
body('Cell', [(0,-.158,-.11,.065,.105,.053,edge),(0,-.237,-.11,.068,.02,.055,orange)])
body('Emitter', [(0,-.03,-.515,.058,.058,.01,glow)])
nodes.append(dict(name='Pivot',children=[0,1,2]))
def turn(yaw, pitch, roll=0):
    y,p,r = (math.radians(a)/2 for a in (yaw,pitch,roll))
    sy,cy,sp,cp,sr,cr = math.sin(y),math.cos(y),math.sin(p),math.cos(p),math.sin(r),math.cos(r)
    return (cy*sp*cr+sy*cp*sr, sy*cp*cr-cy*sp*sr, cy*cp*sr-sy*sp*cr, cy*cp*cr+sy*sp*sr)
# The app only mirrors this node. import_guns.py gives every other gun the same Mount, Pivot and clips.
nodes.append(dict(name='Mount',children=[3],translation=[.26,-.33,-.92],rotation=turn(17,10)))
def clip(name, *tracks):
    channels, samplers = [], []
    for node, path, times, values in tracks:
        channels.append(dict(sampler=len(samplers),target=dict(node=node,path=path)))
        samplers.append(dict(input=buffer(times,1,True),output=buffer([x for v in values for x in v],len(values[0]))))
    animations.append(dict(name=name,channels=channels,samplers=samplers))
zero, still = (0,0,0), (0,0,0,1)
# Idle also returns every animated part to rest, which cancels an interrupted reload.
clip('Idle',(4,'translation',[0,1,2],[(.26,-.33,-.92),(.26,-.324,-.92),(.26,-.33,-.92)]),
     (3,'translation',[0,2],[zero,zero]),(3,'rotation',[0,2],[still,still]),
     (1,'translation',[0,2],[zero,zero]))
clip('Fire',(3,'translation',[0,.035,.16],[zero,(0,.025,.065),zero]))
steps = [i/10 for i in range(21)]
lean = [math.sin(math.pi*t/2) for t in steps]
clip('Reload',(1,'translation',[0,.35,.6,1.3,1.65,2],[zero,zero,(0,-.28,0),(0,-.28,0),zero,zero]),
     (3,'translation',steps,[(0,-.04*k,0) for k in lean]),(3,'rotation',steps,[turn(0,0,35*k) for k in lean]))
model = dict(asset=dict(version='2.0'), scene=0, scenes=[dict(nodes=[4])], nodes=nodes, meshes=meshes,
             extensionsUsed=['KHR_materials_unlit'], materials=[dict(doubleSided=True,
             extensions=dict(KHR_materials_unlit={}))], buffers=[dict(byteLength=len(data))],
             bufferViews=views, accessors=access, animations=animations)
header = json.dumps(model,separators=(',',':')).encode()
header += b' '*(-len(header)%4)
(root/'assets/guns/projector.glb').write_bytes(struct.pack('<4sIII4s',b'glTF',2,28+len(header)+len(data),
    len(header),b'JSON') + header + struct.pack('<I4s',len(data),b'BIN\0') + data)
