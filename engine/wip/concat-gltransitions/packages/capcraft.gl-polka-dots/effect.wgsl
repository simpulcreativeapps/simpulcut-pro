// Polka Dots: ported from gl-transitions `PolkaDotsCurtain.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: bobylito. Licence: MIT; see THIRD_PARTY_NOTICES.
// The incoming image appears through growing polka dots
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { dots: f32, center_x: f32, center_y: f32 }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}


const g_SQRT_2: f32 = 1.414213562373;
fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var nextImage: bool = distance(fract(uv * params.dots), vec2<f32>(0.5, 0.5)) < (frame.progress / distance(uv, vec2<f32>(params.center_x, params.center_y)));
    return select(g_from(uv), g_to(uv), nextImage);
}
