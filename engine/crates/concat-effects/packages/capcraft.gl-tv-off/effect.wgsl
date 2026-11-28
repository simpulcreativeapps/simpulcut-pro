// TV Off: ported from gl-transitions `TvTurnOff.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// The outgoing image collapses into a glowing line and a dot, like an old TV turned off, then the incoming image powers on from the dot
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { color: vec4<f32>, glow: f32 }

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


fn g_getColor(uv_in: vec2<f32>, isFrom_in: bool) -> vec4<f32> {
    var uv: vec2<f32> = uv_in;
    var isFrom: bool = isFrom_in;
    return select(g_to(uv), g_from(uv), isFrom);
}

fn g_screen(uv_in: vec2<f32>, t_in: f32, isFrom_in: bool) -> vec4<f32> {
    var uv: vec2<f32> = uv_in;
    var t: f32 = t_in;
    var isFrom: bool = isFrom_in;
    var collapse: f32 = smoothstep(0.0, 0.4, t);
    var shrink: f32 = smoothstep(0.3, 0.65, t);
    var fade: f32 = 0.4 * smoothstep(0.75, 1.0, t);
    var radius: f32 = 0.01 * (1.0 - fade);
    var size: vec2<f32> = vec2<f32>(mix(0.5 * g_ratio(), radius, shrink), mix(0.5, radius, collapse));
    var p: vec2<f32> = (uv - 0.5) * vec2<f32>(g_ratio(), 1.0);
    var q: vec2<f32> = clamp(0.5 + 0.5 * p / size, vec2<f32>(0.0), vec2<f32>(1.0));
    var c: vec4<f32> = g_getColor(q, isFrom);
    var white: f32 = smoothstep(0.4, 1.0, collapse);
    var light: vec4<f32> = vec4<f32>(mix(min(c.xyz * (1.0 + 2.0 * collapse), vec3<f32>(1.0)), vec3<f32>(1.0), white), c.w);
    var d: vec2<f32> = abs(p) - size;
    var dist: f32 = length(max(d, vec2<f32>(0.0))) + min(max(d.x, d.y), 0.0);
    var inside: f32 = clamp(1.0 - dist / 0.004, 0.0, 1.0);
    var mid: vec4<f32> = g_getColor(vec2<f32>(0.5), isFrom);
    var halo: vec4<f32> = vec4<f32>(mix(mix(mid.xyz, vec3<f32>(1.0), 0.7), vec3<f32>(1.0, 0.92, 0.8), shrink), mid.w);
    var h: f32 = 1.0 - exp(-2.0 * params.glow * white * exp(-max(dist, 0.0) / (0.02 + 0.04 * shrink)));
    var col: vec4<f32> = mix(params.color, halo, h * (1.0 - fade));
    return mix(col, light, inside * (1.0 - fade));
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    if (frame.progress < 0.5) {
        return g_screen(uv, 2.0 * frame.progress, true);
    }
    return g_screen(uv, 2.0 - 2.0 * frame.progress, false);
}
