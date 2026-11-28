// Ink Dissolve: ported from gl-transitions `PerlinDissolve.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: Rich Harris. Licence: MIT; see THIRD_PARTY_NOTICES.
// The incoming image appears through blobs of Perlin noise
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { scale: f32, smoothness: f32, seed: f32 }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}


fn g_random(co_in: vec2<f32>) -> f32 {
    var co: vec2<f32> = co_in;
    var a: f32 = params.seed;
    var b: f32 = 78.233;
    var c: f32 = 43758.5453;
    var dt: f32 = dot(co.xy, vec2<f32>(a, b));
    var sn: f32 = ((dt) - (3.14) * floor((dt) / (3.14)));
    return fract(sin(sn) * c);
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

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var from_: vec4<f32> = g_from(uv);
    var to: vec4<f32> = g_to(uv);
    var n: f32 = g_noise(uv * params.scale);
    var p: f32 = mix(-params.smoothness, 1.0 + params.smoothness, frame.progress);
    var lower: f32 = p - params.smoothness;
    var higher: f32 = p + params.smoothness;
    var q: f32 = smoothstep(lower, higher, n);
    return mix(from_, to, 1.0 - q);
}
