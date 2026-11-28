// Overexposure: ported from gl-transitions `Overexposure.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: Ben Zhang. Licence: MIT; see THIRD_PARTY_NOTICES.
// A crossfade through a washed-out, overexposed white
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { strength: f32 }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}


const g_PI: f32 = 3.141592653589793;
fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var from_: vec4<f32> = g_from(uv);
    var to: vec4<f32> = g_to(uv);
    var from_m: f32 = 1.0 - frame.progress + sin(g_PI * frame.progress) * params.strength;
    var to_m: f32 = frame.progress + sin(g_PI * frame.progress) * params.strength;
    return vec4<f32>(from_.x * from_.w * from_m + to.x * to.w * to_m, from_.y * from_.w * from_m + to.y * to.w * to_m, from_.z * from_.w * from_m + to.z * to.w * to_m, mix(from_.w, to.w, frame.progress));
}
