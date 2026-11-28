// Morph: ported from gl-transitions `Morph.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: paniq. Licence: MIT; see THIRD_PARTY_NOTICES.
// A crossfade in which each image is displaced by the other's colors, like a morph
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


fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var p: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var ca: vec4<f32> = g_from(p);
    var cb: vec4<f32> = g_to(p);
    var oa: vec2<f32> = (((ca.xy + ca.z) * 0.5) * 2.0 - 1.0);
    var ob: vec2<f32> = (((cb.xy + cb.z) * 0.5) * 2.0 - 1.0);
    var oc: vec2<f32> = mix(oa, ob, 0.5) * params.strength;
    var w0: f32 = frame.progress;
    var w1: f32 = 1.0 - w0;
    return mix(g_from(p + oc * w0), g_to(p - oc * w1), frame.progress);
}
