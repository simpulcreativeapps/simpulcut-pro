// Pinwheel: ported from gl-transitions `Pinwheel.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: Mr Speaker. Licence: MIT; see THIRD_PARTY_NOTICES.
// A spinning pinwheel reveals the incoming image
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { speed: f32 }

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
    var circPos: f32 = atan2(p.y - 0.5, p.x - 0.5) + frame.progress * params.speed;
    var modPos: f32 = ((circPos) - (3.1415 / 4.0) * floor((circPos) / (3.1415 / 4.0)));
    var signed: f32 = sign(frame.progress * (3.1415 / 4.0 + 0.01) - 0.01 - modPos);
    return mix(g_to(p), g_from(p), step(signed, 0.5));
}
