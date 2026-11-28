// Random Squares: ported from gl-transitions `RandomSquares.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// The incoming image appears in random squares
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { size_x: f32, size_y: f32, smoothness: f32 }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}


fn g_rand(co_in: vec2<f32>) -> f32 {
    var co: vec2<f32> = co_in;
    return fract(sin(dot(co.xy, vec2<f32>(12.9898, 78.233))) * 43758.5453);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var p: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var r: f32 = g_rand(floor(vec2<f32>(vec2<i32>(i32(params.size_x), i32(params.size_y))) * p));
    var m: f32 = smoothstep(0.0, -params.smoothness, r - (frame.progress * (1.0 + params.smoothness)));
    return mix(g_from(p), g_to(p), m);
}
