// Zoom Wipe: ported from gl-transitions `ZoomWipeLeft.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: Handk. Licence: MIT; see THIRD_PARTY_NOTICES.
// Zooms into the outgoing image, then the incoming one wipes in from right to left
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
    if (amount < 0.5) {
        return 0.5 + ((uv - 0.5) * (1.0 - amount));
    } else {
        return 0.5 + ((uv - 0.5) * (amount));
    }
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var nQuick: f32 = clamp(params.zoom_quickness, 0.0, 0.5);
    if (frame.progress < 0.5) {
        var c: vec4<f32> = mix(g_from(g_zoom(uv, smoothstep(0.0, nQuick, frame.progress))), g_to(uv), step(0.5, frame.progress));
        return c;
    } else {
        var p: vec2<f32> = uv.xy / vec2<f32>(1.0).xy;
        var d: vec4<f32> = g_from(p);
        var e: vec4<f32> = g_to(p);
        var f: vec4<f32> = mix(d, e, step(1.0 - p.x, (frame.progress - 0.5) * 2.0));
        return f;
    }
}
