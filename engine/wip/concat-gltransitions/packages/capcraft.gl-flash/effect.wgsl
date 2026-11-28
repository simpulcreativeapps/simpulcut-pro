// Flash: ported from gl-transitions `FlashFade.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// A crossfade that brightens toward a color in the middle
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { color: vec4<f32> }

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
    return mix(g_from(uv) + vec4<f32>(frame.progress * params.color.xyz, 0.0), g_to(uv) + vec4<f32>((1.0 - frame.progress) * params.color.xyz, 0.0), frame.progress);
}
