// Pixelate: ported from gl-transitions `Pixelize.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// Both images pixelate, crossfade, then sharpen again
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { squares_min_x: f32, squares_min_y: f32, steps: f32 }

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
    var d: f32 = min(frame.progress, 1.0 - frame.progress);
    var dist: f32 = select(d, ceil(d * f32(i32(params.steps))) / f32(i32(params.steps)), i32(params.steps) > 0);
    var squareSize: vec2<f32> = 2.0 * dist / vec2<f32>(vec2<i32>(i32(params.squares_min_x), i32(params.squares_min_y)));
    var p: vec2<f32> = select(uv, (floor(uv / squareSize) + 0.5) * squareSize, dist > 0.0);
    return mix(g_from(p), g_to(p), frame.progress);
}
