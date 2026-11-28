// Honeycomb: ported from gl-transitions `Honeycomb.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// The image splits into hexagons that spin and shrink away in a wave from the center, uncovering the incoming image
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { size: f32 }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_ratio() -> f32 {
    return frame.size.x / max(frame.size.y, 1.0);
}


fn g_hexDist(p_in: vec2<f32>) -> f32 {
    var p: vec2<f32> = p_in;
    p = abs(p);
    return max(p.x, dot(p, vec2<f32>(0.5, 0.8660254)));
}

fn g_rotation(a_in: f32) -> mat2x2<f32> {
    var a: f32 = a_in;
    return mat2x2<f32>(cos(a), sin(a), -sin(a), cos(a));
}

fn g_hexMask(local_in: vec2<f32>, s_in: f32, a_in: f32, e_in: f32) -> f32 {
    var local: vec2<f32> = local_in;
    var s: f32 = s_in;
    var a: f32 = a_in;
    var e: f32 = e_in;
    var r: f32 = (0.52 + e) * s;
    return 1.0 - smoothstep(r - e, r, g_hexDist(g_rotation(-a) * local));
}

fn g_hexUv(uv_in: vec2<f32>, local_in: vec2<f32>, cellToUv_in: vec2<f32>, s_in: f32, a_in: f32) -> vec2<f32> {
    var uv: vec2<f32> = uv_in;
    var local: vec2<f32> = local_in;
    var cellToUv: vec2<f32> = cellToUv_in;
    var s: f32 = s_in;
    var a: f32 = a_in;
    return uv + cellToUv * (g_rotation(-a) * local / max(s, 0.001) - local);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var toCells: vec2<f32> = vec2<f32>(g_ratio(), 1.0) * params.size / min(g_ratio(), 1.0);
    var p: vec2<f32> = (uv - 0.5) * toCells;
    var grid: vec2<f32> = vec2<f32>(1.0, 1.7320508);
    var a: vec2<f32> = (floor(p / grid) + 0.5) * grid;
    var b: vec2<f32> = (floor((p - 0.5 * grid) / grid) + 1.0) * grid;
    var center: vec2<f32> = select(b, a, dot(p - a, p - a) < dot(p - b, p - b));
    var local: vec2<f32> = p - center;
    var d: f32 = min(length(center / toCells * vec2<f32>(g_ratio(), 1.0)) / (0.5 * length(vec2<f32>(g_ratio(), 1.0))), 1.0);
    var t: f32 = clamp((frame.progress - 0.6 * d) / 0.4, 0.0, 1.0);
    var s: f32 = 1.0 - smoothstep(0.1, 1.0, t);
    var turn: f32 = 1.8 * t * (2.0 - t);
    var fromTile: vec4<f32> = g_from(g_hexUv(uv, local, 1.0 / toCells, s, turn));
    let sw_1 = fromTile.xyz * (1.0 - 0.3 * t);
    fromTile.x = sw_1.x;
    fromTile.y = sw_1.y;
    fromTile.z = sw_1.z;
    var below: vec4<f32> = g_to(uv);
    let sw_2 = below.xyz * (1.0 - 0.5 * g_hexMask(local - vec2<f32>(0.06, -0.08) * s, s, turn, 0.2));
    below.x = sw_2.x;
    below.y = sw_2.y;
    below.z = sw_2.z;
    return mix(below, fromTile, g_hexMask(local, s, turn, 0.03));
}
