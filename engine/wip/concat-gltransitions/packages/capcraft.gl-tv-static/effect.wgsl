// TV Static: ported from gl-transitions `TvStatic.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: Brandon Anzaldi. Licence: MIT; see THIRD_PARTY_NOTICES.
// Cuts to full-screen TV static, then to the incoming image
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { offset: f32 }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}


fn g_noise(co_in: vec2<f32>) -> f32 {
    var co: vec2<f32> = co_in;
    var a: f32 = 12.9898;
    var b: f32 = 78.233;
    var c: f32 = 43758.5453;
    var dt: f32 = dot(co.xy * frame.progress, vec2<f32>(a, b));
    var sn: f32 = ((dt) - (3.14) * floor((dt) / (3.14)));
    return fract(sin(sn) * c);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var p: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    if (frame.progress < params.offset) {
        return g_from(p);
    } else if (frame.progress > (1.0 - params.offset)) {
        return g_to(p);
    } else {
        return vec4<f32>(vec3<f32>(g_noise(p)), max(g_from(p).w, g_to(p).w));
    }
}
