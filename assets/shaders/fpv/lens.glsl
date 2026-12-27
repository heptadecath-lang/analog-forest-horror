// output uv -> rectilinear source uv. Corners map to corners, centre is magnified.
uniform float uAspect;
uniform float uLensK;
vec2 lensMap(vec2 uv) {
  vec2 p = (uv * 2.0 - 1.0) * vec2(uAspect, 1.0);
  p *= (1.0 + uLensK * dot(p, p)) / (1.0 + uLensK * (uAspect * uAspect + 1.0));
  return p / vec2(uAspect, 1.0) * 0.5 + 0.5;
}
