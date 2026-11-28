// Cross Warp: ported from gl-transitions `CrossWarp.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: Eke Péter <peterekepeter@gmail.com>. Licence: MIT; see THIRD_PARTY_NOTICES.
// The outgoing image zooms in while the incoming one zooms out into place, sweeping from right to left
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
    var p: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var x: f32 = frame.progress;
    x = smoothstep(0.0, 1.0, (x * 2.0 + p.x - 1.0));
    return mix(g_from((p - 0.5) * (1.0 - x) + 0.5), g_to((p - 0.5) * x + 0.5), x);
}
