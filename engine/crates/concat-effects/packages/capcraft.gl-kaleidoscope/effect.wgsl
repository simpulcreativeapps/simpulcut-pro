// Kaleidoscope: ported from gl-transitions `Kaleidoscope.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: nwoeanhinnogaehr. Licence: MIT; see THIRD_PARTY_NOTICES.
// A crossfade through a spinning kaleidoscope
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { speed: f32, angle: f32, power: f32 }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}


fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var p: vec2<f32> = uv.xy / vec2<f32>(1.0).xy;
    var q: vec2<f32> = p;
    var t: f32 = pow(frame.progress, params.power) * params.speed;
    p = p - 0.5;
    for (var i: i32 = 0; i < 7; i++) {
        p = vec2<f32>(sin(t) * p.x + cos(t) * p.y, sin(t) * p.y - cos(t) * p.x);
        t += params.angle;
        p = abs(((p) - (2.0) * floor((p) / (2.0))) - 1.0);
    }
    _ = abs(((p) - (1.0) * floor((p) / (1.0))));
    return mix(mix(g_from(q), g_to(q), frame.progress), mix(g_from(p), g_to(p), frame.progress), 1.0 - 2.0 * abs(frame.progress - 0.5));
}
