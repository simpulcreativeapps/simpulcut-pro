// Vortex: ported from gl-transitions `Vortex.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// The outgoing image breaks into hundreds of small squares that a tornado carries away along a spiral around the center, from the eye outward, uncovering the incoming image
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { grid: f32, center_x: f32, center_y: f32, spin: f32, randomness: f32 }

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


const g_GROUPS: i32 = 24;
const g_DURATION: f32 = 0.25;
const g_AA: f32 = 0.0015;
const g_TAU: f32 = 6.2831853;
fn g_hash(n_in: vec2<f32>) -> f32 {
    var n: vec2<f32> = n_in;
    return fract(sin(dot(n, vec2<f32>(12.9898, 78.233))) * 43758.5453);
}

fn g_groupOf(n_in: vec2<f32>, h_in: f32, c_in: vec2<f32>, maxR_in: f32) -> i32 {
    var n: vec2<f32> = n_in;
    var h: f32 = h_in;
    var c: vec2<f32> = c_in;
    var maxR: f32 = maxR_in;
    var r: f32 = min(length((n + 0.5) * h - c) / (0.85 * maxR), 1.0);
    var key: f32 = clamp(mix(r * sqrt(r), g_hash(n), clamp(params.randomness, 0.0, 1.0)), 0.0, 0.9999);
    return i32(floor(key * f32(g_GROUPS)));
}

fn g_flight(g_in: i32) -> f32 {
    var g: i32 = g_in;
    var delay: f32 = f32(g) / f32(g_GROUPS) * (1.0 - g_DURATION);
    return clamp((frame.progress - delay) / g_DURATION, 0.0, 1.0);
}

fn g_premultiplied(c_in: vec4<f32>) -> vec4<f32> {
    var c: vec4<f32> = c_in;
    return vec4<f32>(c.xyz * c.w, c.w);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var aspect: vec2<f32> = vec2<f32>(g_ratio(), 1.0);
    var p: vec2<f32> = uv * aspect;
    var c: vec2<f32> = vec2<f32>(params.center_x, params.center_y) * aspect;
    var maxR: f32 = max(max(length(c), length(c - vec2<f32>(g_ratio(), 0.0))), max(length(c - vec2<f32>(0.0, 1.0)), length(c - aspect)));
    var h: f32 = 1.0 / f32(select(i32(params.grid), 1, i32(params.grid) < 1));
    var reach: f32 = 0.7 * maxR;
    var n0: vec2<f32> = floor(p / h);
    var k: f32 = smoothstep(0.0, 0.05, g_flight(g_groupOf(n0, h, c, maxR)));
    var col: vec4<f32> = select(select(mix(g_premultiplied(g_from(uv)), g_premultiplied(g_to(uv)), k), g_premultiplied(g_to(uv)), k >= 1.0), g_premultiplied(g_from(uv)), k <= 0.0);
    for (var k: i32 = 0; k < g_GROUPS; k++) {
        var g: i32 = g_GROUPS - 1 - k;
        var s: f32 = g_flight(g);
        if (s <= 0.0 || s >= 1.0) {
            continue;
        }
        var e: f32 = s * s;
        var angle: f32 = params.spin * g_TAU * e * 2.0 / (1.0 + 6.0 * f32(g) / f32(g_GROUPS));
        var push: f32 = reach * e * s;
        var size: f32 = (1.0 + 0.35 * sin(3.1415927 * s)) * (1.0 - s * s * s);
        var ca: f32 = cos(angle);
        var sa: f32 = sin(angle);
        var rot: mat2x2<f32> = mat2x2<f32>(ca, sa, -sa, ca);
        var u: vec2<f32> = (p - c) * rot;
        var ru: f32 = length(u);
        var guess: vec2<f32> = c + (select(vec2<f32>(0.0), u / ru, ru > 0.0)) * max(ru - push, 0.0);
        var ng: vec2<f32> = floor(guess / h);
        for (var j: i32 = -1; j <= 1; j++) {
            for (var i: i32 = -1; i <= 1; i++) {
                var n: vec2<f32> = ng + vec2<f32>(f32(i), f32(j));
                if (g_groupOf(n, h, c, maxR) != g) {
                    continue;
                }
                var home: vec2<f32> = (n + 0.5) * h;
                var rel: vec2<f32> = home - c;
                var rr: f32 = length(rel);
                var dir: vec2<f32> = select(vec2<f32>(0.0), rel / rr, rr > 0.0);
                var pos: vec2<f32> = c + rot * (dir * (rr + push));
                var tumble: f32 = angle + (g_hash(n + 17.0) - 0.5) * 3.0 * e * sign(params.spin);
                var ct: f32 = cos(tumble);
                var st: f32 = sin(tumble);
                var d: vec2<f32> = ((p - pos) * mat2x2<f32>(ct, st, -st, ct)) / max(size, 1e-4);
                var edge: f32 = 0.5 * h - max(abs(d.x), abs(d.y));
                var cov: f32 = clamp(edge * size / (2.0 * g_AA) + 0.5, 0.0, 1.0);
                var src: vec2<f32> = home + d;
                if (cov <= 0.0 || src.x < 0.0 || src.y < 0.0 || src.x > g_ratio() || src.y > 1.0) {
                    continue;
                }
                var piece: vec4<f32> = g_premultiplied(g_from(src / aspect)) * cov;
                col = piece + col * (1.0 - piece.w);
            }
        }
    }
    return select(vec4<f32>(0.0), vec4<f32>(col.xyz / col.w, col.w), col.w > 0.0);
}
