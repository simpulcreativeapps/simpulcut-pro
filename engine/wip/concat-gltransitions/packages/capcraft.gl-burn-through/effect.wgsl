// Burn Through: ported from gl-transitions `BurnThrough.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: liubailin2020@gmail.com. Licence: MIT; see THIRD_PARTY_NOTICES.
// The outgoing image burns away in noisy, glowing patches
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { burn_color: vec4<f32> }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}


fn g_random(st_in: vec2<f32>) -> f32 {
    var st: vec2<f32> = st_in;
    return fract(sin(dot(st.xy, vec2<f32>(12.9898, 78.233))) * 43758.5453123);
}

fn g_noise(st_in: vec2<f32>) -> f32 {
    var st: vec2<f32> = st_in;
    var i: vec2<f32> = floor(st);
    var f: vec2<f32> = fract(st);
    var a: f32 = g_random(i);
    var b: f32 = g_random(i + vec2<f32>(1.0, 0.0));
    var c: f32 = g_random(i + vec2<f32>(0.0, 1.0));
    var d: f32 = g_random(i + vec2<f32>(1.0, 1.0));
    var u: vec2<f32> = f * f * (3.0 - 2.0 * f);
    return mix(a, b, u.x) + (c - a) * u.y * (1.0 - u.x) + (d - b) * u.x * u.y;
}

const g_OCTAVES = 4;
fn g_fbm(st_in: vec2<f32>) -> f32 {
    var st: vec2<f32> = st_in;
    var value: f32 = 0.0;
    var amplitude: f32 = 0.5;
    for (var i: i32 = 0; i < g_OCTAVES; i++) {
        value += amplitude * g_noise(st);
        st *= 2.0;
        amplitude *= 0.5;
    }
    return value;
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var from_: vec4<f32> = g_from(uv);
    var to: vec4<f32> = g_to(uv);
    var n: f32 = g_fbm(uv * 4.0);
    var e: f32 = frame.progress * 1.05 - 0.05;
    var l: f32 = smoothstep(e, e + 0.05, n);
    var edge: f32 = (1.0 - l) * l * 5.0;
    return mix(to, from_, l) + vec4<f32>(params.burn_color.xyz, 0.0) * edge;
}
