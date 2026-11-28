// Sphere: ported from gl-transitions `Sphere.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// The outgoing image wraps itself onto a shaded ball that shrinks and rolls away, revealing the incoming image under its shadow
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { direction_x: f32, direction_y: f32, size: f32, shading: f32, shadow: f32 }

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


const g_PI: f32 = 3.14159265;
const g_AA: f32 = 0.0015;
const g_LIGHT: vec3<f32> = vec3<f32>(-0.5, 0.6, 1.0) / 1.2689;
fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var b: vec4<f32> = g_to(uv);
    var dir: vec2<f32> = select(vec2<f32>(1.0, 0.0), normalize(vec2<f32>(params.direction_x, params.direction_y)), length(vec2<f32>(params.direction_x, params.direction_y)) > 0.0);
    var side: vec2<f32> = vec2<f32>(-dir.y, dir.x);
    var p: vec2<f32> = (uv - 0.5) * vec2<f32>(g_ratio(), 1.0);
    var shorter: f32 = min(g_ratio(), 1.0);
    var r0: f32 = clamp(params.size, 0.1, 0.5) * shorter;
    var w: f32 = clamp(frame.progress / 0.45, 0.0, 1.0);
    w = 1.0 - (1.0 - w) * (1.0 - w);
    var away: f32 = smoothstep(0.3, 1.0, frame.progress);
    away *= away;
    var wrapped: f32 = r0 / max(w, 1e-4);
    var radius: f32 = wrapped * mix(1.0, 0.5, away);
    var tight: f32 = mix(1.0, min(1.0, 0.48 * shorter / (g_PI * r0)), w * w);
    var paper: f32 = radius * tight;
    var e: f32 = 0.5 * (abs(dir.x) * g_ratio() + abs(dir.y));
    var full: f32 = e + 1.1 * r0 + 2.0 * g_AA;
    var travel: f32 = away * full;
    var center: vec2<f32> = dir * travel;
    var angle: f32 = -2.0 * full * log(1.0 - 0.5 * away) / wrapped;
    var d: vec2<f32> = p - center;
    var r: f32 = length(d);
    var sd: vec2<f32> = d - vec2<f32>(0.25, -0.3) * radius * w;
    var sh: f32 = params.shadow * w * (1.0 - smoothstep(0.6 * radius, 1.4 * radius, length(sd)));
    var bg: vec4<f32> = vec4<f32>(b.xyz * b.w * (1.0 - sh), b.w);
    var ball: vec4<f32> = vec4<f32>(0.0);
    var cover: f32 = 1.0 - smoothstep(radius - g_AA, radius + g_AA, r);
    if (cover > 0.0) {
        var nd: vec2<f32> = d / radius;
        var n: vec3<f32> = vec3<f32>(nd, sqrt(max(1.0 - dot(nd, nd), 0.0)));
        var u: f32 = dot(n.xy, dir);
        var s: f32 = dot(n.xy, side);
        var cu: f32 = cos(angle);
        var su: f32 = sin(angle);
        var q: vec3<f32> = vec3<f32>(u * cu - n.z * su, s, u * su + n.z * cu);
        var lq: f32 = length(q.xy);
        var arc: f32 = atan2(lq, q.z) * paper;
        var img: vec2<f32> = select(vec2<f32>(0.0), (q.x * dir + q.y * side) / lq * arc, lq > 0.0);
        var iuv: vec2<f32> = img / vec2<f32>(g_ratio(), 1.0) + 0.5;
        var edge: vec2<f32> = min(iuv, 1.0 - iuv) * vec2<f32>(g_ratio(), 1.0);
        var inside: f32 = cover * smoothstep(-g_AA, g_AA, min(edge.x, edge.y));
        if (inside > 0.0) {
            var c: vec4<f32> = g_from(clamp(iuv, vec2<f32>(0.0), vec2<f32>(1.0)));
            var diff: f32 = max(dot(n, g_LIGHT), 0.0);
            var spec: f32 = pow(max(reflect(-g_LIGHT, n).z, 0.0), 24.0);
            var k: f32 = params.shading * w;
            var lit: vec3<f32> = c.xyz * mix(1.0, 0.25 + 0.85 * diff, k) + 0.35 * k * spec;
            ball = vec4<f32>(clamp(lit, vec3<f32>(0.0), vec3<f32>(1.0)) * c.w, c.w) * inside;
        }
    }
    var c: vec4<f32> = ball + bg * (1.0 - ball.w);
    return select(vec4<f32>(0.0), vec4<f32>(c.xyz / c.w, c.w), c.w > 0.0);
}
