// Flip: ported from gl-transitions `SimpleFlip.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: nwoeanhinnogaehr. Licence: MIT; see THIRD_PARTY_NOTICES.
// The outgoing image flips around the vertical axis into the incoming one
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { unused: f32 }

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
    var q: vec2<f32> = uv;
    uv.x = (uv.x - 0.5) / abs(frame.progress - 0.5) * 0.5 + 0.5;
    var a: vec4<f32> = g_from(uv);
    var b: vec4<f32> = g_to(uv);
    return mix(a, b, step(0.5, frame.progress)) * step(abs(q.x - 0.5), abs(frame.progress - 0.5));
}
