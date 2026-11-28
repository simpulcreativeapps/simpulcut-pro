// Zoom Through: ported from gl-transitions `SimpleZoom.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: 0gust1. Licence: MIT; see THIRD_PARTY_NOTICES.
// Zooms into the outgoing image, then fades to the incoming one
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { zoom_quickness: f32 }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}


fn g_zoom(uv_in: vec2<f32>, amount_in: f32) -> vec2<f32> {
    var uv: vec2<f32> = uv_in;
    var amount: f32 = amount_in;
    return 0.5 + ((uv - 0.5) * (1.0 - amount));
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var nQuick: f32 = clamp(params.zoom_quickness, 0.2, 1.0);
    return mix(g_from(g_zoom(uv, smoothstep(0.0, nQuick, frame.progress))), g_to(uv), smoothstep(nQuick - 0.2, 1.0, frame.progress));
}
