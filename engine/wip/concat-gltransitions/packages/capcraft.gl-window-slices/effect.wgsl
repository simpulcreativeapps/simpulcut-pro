// Window Slices: ported from gl-transitions `WindowSlices.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// The incoming image appears through vertical slices that widen
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { count: f32, smoothness: f32 }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}


fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var p: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var pr: f32 = smoothstep(-params.smoothness, 0.0, p.x - frame.progress * (1.0 + params.smoothness));
    var s: f32 = step(pr, fract(params.count * p.x));
    return mix(g_from(p), g_to(p), s);
}
