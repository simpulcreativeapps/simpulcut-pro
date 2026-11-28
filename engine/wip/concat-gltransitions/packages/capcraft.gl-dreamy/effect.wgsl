// Dreamy: ported from gl-transitions `Dreamy.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: mikolalysenko. Licence: MIT; see THIRD_PARTY_NOTICES.
// A crossfade with a gentle wavy distortion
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


fn g_offset(progress__in: f32, x_in: f32, theta_in: f32) -> vec2<f32> {
    var progress_: f32 = progress__in;
    var x: f32 = x_in;
    var theta: f32 = theta_in;
    var phase: f32 = progress_ * progress_ + progress_ + theta;
    var shifty: f32 = 0.03 * progress_ * cos(10.0 * (progress_ + x));
    return vec2<f32>(0, shifty);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var p: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    return mix(g_from(p + g_offset(frame.progress, p.x, 0.0)), g_to(p + g_offset(1.0 - frame.progress, p.x, 3.14)), frame.progress);
}
