// Glow: ported from gl-transitions `GlowDissolve.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: hjm1fb. Licence: MIT; see THIRD_PARTY_NOTICES.
// The incoming image spreads over the outgoing one with a hot, glowing edge
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { u_line_width: f32, u_spread_clr: vec4<f32>, u_hot_clr: vec4<f32>, u_pow: f32, u_intensity: f32 }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}


fn g_hash(p_in: vec2<f32>) -> vec2<f32> {
    var p: vec2<f32> = p_in;
    p = vec2<f32>(dot(p, vec2<f32>(127.1, 311.7)), dot(p, vec2<f32>(269.5, 183.3)));
    return -1.0 + 2.0 * fract(sin(p) * 43758.5453123);
}

fn g_noise(p_in: vec2<f32>) -> f32 {
    var p: vec2<f32> = p_in;
    var K1: f32 = 0.366025404;
    var K2: f32 = 0.211324865;
    var i: vec2<f32> = floor(p + (p.x + p.y) * K1);
    var a: vec2<f32> = p - i + (i.x + i.y) * K2;
    var m: f32 = step(a.y, a.x);
    var o: vec2<f32> = vec2<f32>(m, 1.0 - m);
    var b: vec2<f32> = a - o + K2;
    var c: vec2<f32> = a - 1.0 + 2.0 * K2;
    var h: vec3<f32> = max(0.5 - vec3<f32>(dot(a, a), dot(b, b), dot(c, c)), vec3<f32>(0.0));
    var n: vec3<f32> = h * h * h * h * vec3<f32>(dot(a, g_hash(i + 0.0)), dot(b, g_hash(i + o)), dot(c, g_hash(i + 1.0)));
    return dot(n, vec3<f32>(70.0));
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var from_: vec4<f32> = g_from(uv);
    var to: vec4<f32> = g_to(uv);
    var outColor: vec4<f32>;
    var burn: f32;
    burn = 0.5 + 0.5 * (0.299 * from_.x + 0.587 * from_.y + 0.114 * from_.z);
    var show: f32 = burn - frame.progress;
    if (show < 0.001) {
        outColor = to;
    } else {
        var factor: f32 = 1.0 - smoothstep(0.0, params.u_line_width, show);
        var burnColor: vec3<f32> = mix(params.u_spread_clr.xyz, params.u_hot_clr.xyz, factor);
        burnColor = pow(burnColor, vec3<f32>(params.u_pow)) * params.u_intensity;
        var finalRGB: vec3<f32> = mix(from_.xyz, burnColor, factor * step(0.0001, frame.progress));
        outColor = vec4<f32>(finalRGB, from_.w);
    }
    return outColor;
}
