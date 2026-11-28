// Wind: ported from gl-transitions `Wind.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// A ragged left-to-right wipe, as if the image was blown away by the wind
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { size: f32, reversed: f32 }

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
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var x: f32 = select(uv.x, 1.0 - uv.x, (params.reversed > 0.5));
    var r: f32 = g_rand(vec2<f32>(0, uv.y));
    var m: f32 = smoothstep(0.0, -params.size, x * (1.0 - params.size) + params.size * r - (frame.progress * (1.0 + params.size)));
    return mix(g_from(uv), g_to(uv), m);
}
