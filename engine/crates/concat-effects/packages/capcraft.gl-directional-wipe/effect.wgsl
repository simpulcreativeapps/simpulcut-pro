// Soft Wipe: ported from gl-transitions `DirectionalWipe.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// A straight wipe in any direction, diagonal and soft-edged by default; a smoothness of 0 gives a hard edge
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { direction_x: f32, direction_y: f32, smoothness: f32 }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}


const g_center: vec2<f32> = vec2<f32>(0.5, 0.5);
fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var v: vec2<f32> = normalize(vec2<f32>(params.direction_x, params.direction_y));
    v /= abs(v.x) + abs(v.y);
    var d: f32 = v.x * g_center.x + v.y * g_center.y;
    var m: f32 = (1.0 - step(frame.progress, 0.0)) * (1.0 - smoothstep(-params.smoothness, 0.0, v.x * uv.x + v.y * uv.y - (d - 0.5 + frame.progress * (1.0 + params.smoothness))));
    return mix(g_from(uv), g_to(uv), m);
}
