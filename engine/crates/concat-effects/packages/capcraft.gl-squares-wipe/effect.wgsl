// Squares Wipe: ported from gl-transitions `SquaresWipe.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// Squares grow along a diagonal sweep to reveal the incoming image
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { squares_x: f32, squares_y: f32, direction_x: f32, direction_y: f32, smoothness: f32 }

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
    var p: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var v: vec2<f32> = normalize(vec2<f32>(params.direction_x, params.direction_y));
    v /= abs(v.x) + abs(v.y);
    var d: f32 = v.x * g_center.x + v.y * g_center.y;
    var offset: f32 = params.smoothness;
    var pr: f32 = smoothstep(-offset, 0.0, v.x * p.x + v.y * p.y - (d - 0.5 + frame.progress * (1.0 + offset)));
    var squarep: vec2<f32> = fract(p * vec2<f32>(vec2<i32>(i32(params.squares_x), i32(params.squares_y))));
    var squaremin: vec2<f32> = vec2<f32>(pr / 2.0);
    var squaremax: vec2<f32> = vec2<f32>(1.0 - pr / 2.0);
    var a: f32 = (1.0 - step(frame.progress, 0.0)) * step(squaremin.x, squarep.x) * step(squaremin.y, squarep.y) * step(squarep.x, squaremax.x) * step(squarep.y, squaremax.y);
    return mix(g_from(p), g_to(p), a);
}
