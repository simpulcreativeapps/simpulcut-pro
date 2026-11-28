// Dreamy Zoom: ported from gl-transitions `DreamyZoom.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: Zeh Fernando. Licence: MIT; see THIRD_PARTY_NOTICES.
// Zooms and rotates into a bright flash, then out to the incoming image
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { rotation: f32, scale: f32 }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_ratio() -> f32 {
    return frame.size.x / max(frame.size.y, 1.0);
}


const g_DEG2RAD = 0.03926990816987241548078304229099;
fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var phase: f32 = select((frame.progress - 0.5) * 2.0, frame.progress * 2.0, frame.progress < 0.5);
    var angleOffset: f32 = select(mix(-params.rotation * g_DEG2RAD, 0.0, phase), mix(0.0, params.rotation * g_DEG2RAD, phase), frame.progress < 0.5);
    var newScale: f32 = select(mix(params.scale, 1.0, phase), mix(1.0, params.scale, phase), frame.progress < 0.5);
    var center: vec2<f32> = vec2<f32>(0, 0);
    var assumedCenter: vec2<f32> = vec2<f32>(0.5, 0.5);
    var p: vec2<f32> = (uv.xy - vec2<f32>(0.5, 0.5)) / newScale * vec2<f32>(g_ratio(), 1.0);
    var angle: f32 = atan2(p.y, p.x) + angleOffset;
    var dist: f32 = distance(center, p);
    p.x = cos(angle) * dist / g_ratio() + 0.5;
    p.y = sin(angle) * dist + 0.5;
    var c: vec4<f32> = select(g_to(p), g_from(p), frame.progress < 0.5);
    return vec4<f32>(c.xyz + (select(mix(1.0, 0.0, phase), mix(0.0, 1.0, phase), frame.progress < 0.5)), c.w);
}
