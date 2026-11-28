// Spiral: ported from gl-transitions `SpiralWipe.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// A spiral arm winds out from the center and widens to reveal the incoming image
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { turns: f32, smoothness: f32, clockwise: f32 }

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


const g_PI = 3.141592653589793;
fn g_arm(s_in: f32, d_in: f32) -> f32 {
    var s: f32 = s_in;
    var d: f32 = d_in;
    var end: f32 = -0.5 + (params.turns + 0.5) / 0.6;
    var tip: f32 = mix(-0.5, end, frame.progress);
    s = max(s, -0.5);
    var width: f32 = sqrt(clamp((tip - s) / max(end - s, 0.001), 0.0, 1.0));
    var e: f32 = params.smoothness + 0.005 * params.turns;
    return smoothstep(0.0, e, width * (0.5 + e) - d);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var q: vec2<f32> = (uv - 0.5) * vec2<f32>(g_ratio(), 1.0) / (0.5 * length(vec2<f32>(g_ratio(), 1.0)));
    var a: f32 = select(atan2(q.x, q.y) / (2.0 * g_PI), 0.0, dot(q, q) < 1e-12);
    a = fract(select(-a, a, (params.clockwise > 0.5)));
    var w: f32 = length(q) * params.turns - a;
    var n: f32 = floor(w);
    var f: f32 = w - n;
    var m: f32 = max(g_arm(n + a, abs(f - 0.5)), max(g_arm(n + 1.0 + a, 1.5 - f), g_arm(n - 1.0 + a, f + 0.5)));
    return mix(g_from(uv), g_to(uv), m);
}
