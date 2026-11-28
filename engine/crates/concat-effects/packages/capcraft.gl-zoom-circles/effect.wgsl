// Zoom Circles: ported from gl-transitions `ZoomInCircles.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: dycm8009. Licence: MIT; see THIRD_PARTY_NOTICES.
// Concentric rings of the outgoing image zoom at different speeds before revealing the incoming one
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

fn g_ratio() -> f32 {
    return frame.size.x / max(frame.size.y, 1.0);
}


fn g_zoom(uv_in: vec2<f32>, amount_in: f32) -> vec2<f32> {
    var uv: vec2<f32> = uv_in;
    var amount: f32 = amount_in;
    return 0.5 + ((uv - 0.5) * amount);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var ratio2: vec2<f32> = vec2<f32>(1.0, 1.0 / g_ratio());
    var r: vec2<f32> = 2.0 * ((vec2<f32>(uv.xy) - 0.5) * ratio2);
    var pro: f32 = frame.progress / 0.8;
    var z: f32 = pro * 0.2;
    var t: f32 = 0.0;
    if (pro > 1.0) {
        z = 0.2 + (pro - 1.0) * 5.0;
        t = clamp((frame.progress - 0.8) / 0.07, 0.0, 1.0);
    }
    if (length(r) < 0.5 + z) {
    } else if (length(r) < 0.8 + z * 1.5) {
        uv = g_zoom(uv, 1.0 - 0.15 * pro);
        t = t * 0.5;
    } else if (length(r) < 1.2 + z * 2.5) {
        uv = g_zoom(uv, 1.0 - 0.2 * pro);
        t = t * 0.2;
    } else {
        uv = g_zoom(uv, 1.0 - 0.25 * pro);
    }
    return mix(g_from(uv), g_to(uv), t);
}
