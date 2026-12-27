#!/usr/bin/env python3
"""Compiles every GLSL ES 3.00 program the renderer builds, with the same #defines, using glslangValidator.
Run in CI before the APK build so a shader error fails the build instead of crashing the phone (issue #8)."""
import os, re, subprocess, sys, tempfile

ROOT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "java", "dev", "analogforest")
src = open(os.path.join(ROOT, "Shaders.kt"), encoding="utf-8").read()
ren = "\n".join(open(os.path.join(ROOT, f), encoding="utf-8").read() for f in sorted(os.listdir(ROOT)) if f.endswith(".kt") and f != "Shaders.kt")

consts = {}
for m in re.finditer(r'(?:private\s+)?const\s+val\s+(\w+)\s*=\s*"((?:[^"\\]|\\.)*)"', src):
    consts[m.group(1)] = bytes(m.group(2), "utf-8").decode("unicode_escape")
for m in re.finditer(r'val\s+(\w+)\s*=\s*((?:\w+\s*\+\s*)?)"""(.*?)"""', src, re.S):
    prefix = m.group(2).strip().rstrip("+").strip()
    consts[m.group(1)] = (consts.get(prefix, "") if prefix else "") + m.group(3)

progs = re.findall(r'Prog\(Shaders\.(\w+),\s*Shaders\.(\w+)(?:,\s*"((?:[^"\\]|\\.)*)")?\)', ren)
if not progs:
    print("no programs found"); sys.exit(1)
failed = 0
with tempfile.TemporaryDirectory() as d:
    for i, (vs, fs, defs) in enumerate(progs):
        defs = bytes(defs or "", "utf-8").decode("unicode_escape")
        for kind, name in (("vert", vs), ("frag", fs)):
            code = consts[name].lstrip().replace("#version 300 es\n", "#version 300 es\n" + defs + "\n", 1)
            path = os.path.join(d, f"p{i}_{name}.{kind}")
            open(path, "w").write(code)
            r = subprocess.run(["glslangValidator", path], capture_output=True, text=True)
            tag = f"{name} [{defs.replace(chr(10), ' ') or 'no defines'}]"
            if r.returncode != 0:
                failed += 1
                print(f"FAIL {tag}\n{r.stdout}{r.stderr}")
            else:
                print(f"ok   {tag}")
    # FX module (fire, smoke, heat haze) builds its own programs outside Shaders.kt
    fx = open(os.path.join(ROOT, "FxShaders.kt"), encoding="utf-8").read()
    for name, code in re.findall(r'const val (\w+) = """(.*?)"""', fx, re.S):
        path = os.path.join(d, f"fx_{name}.{'vert' if name.endswith('VS') else 'frag'}")
        open(path, "w").write(code)
        r = subprocess.run(["glslangValidator", path], capture_output=True, text=True)
        if r.returncode != 0:
            failed += 1
            print(f"FAIL {name}\n{r.stdout}{r.stderr}")
        else:
            print(f"ok   {name}")
    # FPV camera passes live in assets/shaders/fpv
    cam = os.path.join(os.path.dirname(__file__), "..", "assets", "shaders", "fpv")
    lens = open(os.path.join(cam, "lens.glsl"), encoding="utf-8").read()
    for name in sorted(os.listdir(cam)):
        if not name.endswith((".frag", ".vert")):
            continue
        path = os.path.join(d, "cam_" + name)
        open(path, "w").write(open(os.path.join(cam, name), encoding="utf-8").read().replace("//#lens", lens))
        r = subprocess.run(["glslangValidator", path], capture_output=True, text=True)
        if r.returncode != 0:
            failed += 1
            print(f"FAIL fpv/{name}\n{r.stdout}{r.stderr}")
        else:
            print(f"ok   fpv/{name}")
sys.exit(1 if failed else 0)
