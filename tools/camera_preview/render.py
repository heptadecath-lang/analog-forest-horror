#!/usr/bin/env python3
"""Desktop preview of the FPV camera: runs the real shaders from assets/shaders/fpv on a
stand-in scene (ground, road, trees, box tank). usage: render.py poses.txt outdir"""
import math, os, re, sys
import moderngl, numpy as np
from PIL import Image

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
SH = os.path.join(ROOT, "assets", "shaders", "fpv")
read = lambda n: open(os.path.join(SH, n), encoding="utf-8").read()
SUN = np.array([0.78, 0.52, 0.34]); SUN /= np.linalg.norm(SUN)
ctx = moderngl.create_standalone_context(require=300, backend="egl")
prog = lambda fs: ctx.program(vertex_shader=read("fsq.vert"), fragment_shader=fs.replace("//#lens", read("lens.glsl")))
P = {n: prog(read(n + ".frag")) for n in "sky composite bright blur column meter sensor signal".split()}
SCENE = prog("""#version 300 es
precision highp float;
in vec2 vUv; out vec4 o;
uniform mat4 uInvVP, uVP; uniform vec3 uCam, uSun;
float h(vec2 p){ vec3 q=fract(vec3(p.xyx)*.1031); q+=dot(q,q.yzx+33.33); return fract((q.x+q.y)*q.z); }
float vn(vec2 p){ vec2 i=floor(p),f=fract(p); f=f*f*(3.-2.*f); return mix(mix(h(i),h(i+vec2(1,0)),f.x),mix(h(i+vec2(0,1)),h(i+1.),f.x),f.y); }
float best; vec3 bn, bc;
void box(vec3 ro, vec3 rd, vec3 c, vec3 e, vec3 col){
  vec3 m=1./rd, n=m*(ro-c), k=abs(m)*e, a=-n-k, b=-n+k;
  float t0=max(max(a.x,a.y),a.z), t1=min(min(b.x,b.y),b.z);
  if(t0>0. && t0<t1 && t0<best){ best=t0; bn=-sign(rd)*step(a.yzx,a)*step(a.zxy,a); bc=col; }
}
void main(){
  vec4 w=uInvVP*vec4(vUv*2.-1.,1,1); vec3 rd=normalize(w.xyz/w.w-uCam), ro=uCam;
  best=1e9;
  if(rd.y<0.){ float t=-ro.y/rd.y; vec3 p=ro+rd*t;
    float n=vn(p.xz*.09)*.5+vn(p.xz*.45)*.3+vn(p.xz*2.7)*.2;
    float road=1.-smoothstep(3.,4.5,abs(p.x-2.*sin(.008*p.z))+vn(p.xz*.6));
    best=t; bn=vec3(0,1,0);
    bc=mix(mix(vec3(.050,.065,.022),vec3(.19,.15,.07),n),vec3(.22,.155,.095)*(.6+.8*vn(p.xz*1.7)),road); }
  for(int i=0;i<24;i++){ float z=float(i)*19.-40.; float s=h(vec2(i,3));
    box(ro,rd,vec3(-24.-s*30.,2.,z+s*9.),vec3(2.+2.*s,2.+2.*s,3.+3.*s),vec3(.020,.035,.012)*(.6+vn(rd.xy*90.)));
    box(ro,rd,vec3(30.+s*40.,1.8,z),vec3(2.5,1.8+s*2.,4.),vec3(.022,.036,.013)*(.6+vn(rd.yz*90.))); }
  vec3 g=vec3(.055,.070,.035), tr=vec3(.015), c=vec3(1.64,0,120);
  box(ro,rd,c+vec3(-1.4,.5,0),vec3(.35,.5,3.4),tr); box(ro,rd,c+vec3(1.4,.5,0),vec3(.35,.5,3.4),tr);
  box(ro,rd,c+vec3(0,1.15,0),vec3(1.8,.35,3.45),g); box(ro,rd,c+vec3(0,1.85,-.2),vec3(1.25,.38,1.6),g*1.1);
  box(ro,rd,c+vec3(0,1.85,3.6),vec3(.11,.11,2.3),g);
  if(best>600.) discard;
  vec3 p=ro+rd*best;
  o=vec4(bc*(vec3(2.9,2.6,2.1)*max(dot(bn,uSun),0.)+vec3(.55,.62,.75)),1);
  vec4 cp=uVP*vec4(p,1); gl_FragDepth=cp.z/cp.w*.5+.5;
}""")

def tex(w, h, c=4, dtype="f1"):
    t = ctx.texture((w, h), c, dtype=dtype); t.repeat_x = t.repeat_y = False
    return t

def run(p, target, textures=(), depth=False, **u):
    target.use()
    ctx.enable(moderngl.DEPTH_TEST) if depth else ctx.disable(moderngl.DEPTH_TEST)
    for i, (name, t) in enumerate(textures):
        t.use(i); p[name].value = i
    for k, v in u.items():
        if k in p:
            p[k].write(v) if isinstance(v, bytes) else setattr(p[k], "value", v)
    ctx.vertex_array(p, []).render(vertices=3)

def matrices(cam, f, up, aspect):
    f = f / np.linalg.norm(f); s = np.cross(f, up); s /= np.linalg.norm(s); u = np.cross(s, f)
    V = np.eye(4); V[0, :3] = s; V[1, :3] = u; V[2, :3] = -f; V[:3, 3] = -V[:3, :3] @ cam
    t = math.tan(math.radians(50)); n, fa = .5, 700.
    Pm = np.zeros((4, 4)); Pm[0, 0] = 1 / (t * aspect); Pm[1, 1] = 1 / t
    Pm[2, 2] = (fa + n) / (n - fa); Pm[2, 3] = 2 * fa * n / (n - fa); Pm[3, 2] = -1
    VP = Pm @ V
    gl = lambda m: m.T.astype("f4").tobytes()
    return gl(VP), gl(np.linalg.inv(VP))

def osd(img, d):
    src = open(os.path.join(ROOT, "app/src/main/java/dev/analogforest/OsdFont.kt")).read()
    table = "".join(re.findall(r'"([^"]*)"', src.split("TABLE =")[1].split("private val")[0]))
    font = {g[0]: [int(g[2 + 2 * i:4 + 2 * i], 16) for i in range(7)] for g in table.split(" ") if g}
    W, H = img.width // 2, img.height // 2
    s = max(1, round(H / 180)); e = max(1, round(s * .67))
    layer = Image.new("RGBA", (W, H))
    def text(t, x, y, ax=0.0):
        x0 = x - int((len(t) * 6 - 1) * s * ax)
        for colour, grow in (((0, 0, 0, 255), e), ((255, 255, 255, 255), 0)):
            for i, ch in enumerate(t):
                for r, row in enumerate(font.get(ch, [])):
                    for b in range(5):
                        if row & (16 >> b):
                            px, py = x0 + (i * 6 + b) * s, y + r * s
                            layer.paste(colour, (px - grow, py - grow, px + s + grow, py + s + grow))
    mx, my, lh, cx, cy = int(W * .045), int(H * .055), 10 * s, W // 2, H // 2
    text("^%dM" % d["range"], mx, my); text("*%d" % d["rssi"], W - mx, my, 1)
    head = d["head"]
    for deg in range((head - 45) // 15 * 15, head + 61, 15):
        off = (deg - head) / 45
        if -1 <= off <= 1:
            text({0: "N", 90: "E", 180: "S", 270: "W"}.get(deg % 360, "|"), cx + int(off * W * .13), my, .5)
    text("%03d" % head, cx, my + lh, .5); text("-o-", cx, cy - 2 * s, .5)
    text("%dKM/H" % d["kmh"], mx, cy - 4 * s); text("%.1fM" % d["alt"], W - mx, cy - 4 * s, 1)
    base = H - my - 7 * s
    for k, t in enumerate(["#%.1fV" % d["volt"], "#%.2fV" % (d["volt"] / 4), "%.1fA" % d["amp"], "%dMAH" % d["mah"]]):
        text(t, mx, base - (3 - k) * lh)
    text("AUTO" if d["auto"] else "ANGL", W - mx, base - lh, 1); text(d["time"], W - mx, base, 1)
    if d["volt"] < 14.4:
        text("LOW VOLTAGE", cx, int(H * .68), .5)
    layer = layer.resize(img.size, Image.NEAREST)
    return Image.alpha_composite(img.convert("RGBA"), layer).convert("RGB")

def shot(line, outdir, sync=0.0):
    v = line.split(); name = v[0]; x = [float(a) for a in v[1:-1]]
    cam, f, up = np.array(x[0:3]), np.array(x[3:6]), np.array(x[6:9])
    src, uvs, on, glare, noise, thr = x[9:11], x[11:13], x[13], x[14], x[15], x[16]
    SW, SH_, A = 960, 540, 16 / 9
    VP, inv = matrices(cam, f, up, A)
    scene = tex(SW, SH_, dtype="f2"); dt = ctx.depth_texture((SW, SH_)); dt.compare_func = ""
    sfb = ctx.framebuffer([scene], dt); sfb.use(); sfb.clear(0, 0, 0, 1, depth=1.0)
    ctx.depth_func = "<="
    run(SCENE, sfb, depth=True, uInvVP=inv, uVP=VP, uCam=tuple(cam), uSun=tuple(SUN), uZ=0.0)
    run(P["sky"], sfb, depth=True, uInvVP=inv, uCam=tuple(cam), uSunDir=tuple(SUN), uHdr=1.0, uZ=1.0)
    def target(w, h, dtype="f1"):
        t = tex(w, h, dtype=dtype); return t, ctx.framebuffer([t])
    comp, cf = target(SW, SH_, "f2"); br, bf = target(160, 90); ha, haf = target(80, 45); hb, hbf = target(80, 45)
    col, colf = target(160, 1); ae0, a0 = target(1, 1); ae1, a1 = target(1, 1)
    sen, sf = target(852, 480); sig, gf = target(852, 480)
    run(P["composite"], cf, [("uScene", scene), ("uDepth", dt)], uInvVP=inv, uCam=tuple(cam), uFog=.00069, uHdr=1.0, uZ=0.0)
    run(P["bright"], bf, [("uTex", comp)], uInvHdr=1.0, uTexel=(.25 / 160, .25 / 90))
    run(P["blur"], haf, [("uTex", br)], uDir=(1 / 80, 0.0)); run(P["blur"], hbf, [("uTex", ha)], uDir=(0.0, 1 / 45))
    run(P["column"], colf, [("uTex", br)], uAspect=A, uLensK=.22)
    run(P["meter"], a1, [("uBright", br), ("uPrev", ae0), ("uComposite", comp)], uSunSrc=tuple(src), uDt=.033, uReset=1.0)
    run(P["sensor"], sf, [("uTex", comp), ("uHalo", hb), ("uColumn", col), ("uAe", ae1)], uAspect=A, uLensK=.22,
        uInvHdr=1.0, uTexel=(1 / 852, 1 / 480), uTime=3.3, uGlare=glare, uSunUv=tuple(uvs), uSunOn=on,
        uMotion=(0.0, 0.0), uJello=.6, uThrottle=thr, uBlast=0.0, uPropSeed=17.0)
    run(P["signal"], gf, [("uTex", sen)], uRes=(852.0, 480.0), uTime=3.3, uNoise=noise, uSync=sync, uSeed=.63)
    img = Image.frombytes("RGBA", (852, 480), gf.read(components=4)).transpose(Image.FLIP_TOP_BOTTOM).convert("RGB")
    img = img.resize((1280, 720), Image.BILINEAR)
    d = dict(range=int(x[23]), rssi=int(x[20]), head=int(x[22]), kmh=int(x[21]), alt=cam[1], volt=x[17], amp=x[18],
             mah=int(x[19]), time=v[-1], auto=name == "t72_50m")
    osd(img, d).save(os.path.join(outdir, name + ("_sync" if sync else "") + ".png"))
    print(name, "glare %.2f noise %.2f sun_on %.2f" % (glare, noise, on))

if __name__ == "__main__":
    os.makedirs(sys.argv[2], exist_ok=True)
    lines = open(sys.argv[1]).read().split("\n")
    for l in lines:
        if l.strip():
            shot(l, sys.argv[2])
    shot(lines[0], sys.argv[2], sync=0.8)
