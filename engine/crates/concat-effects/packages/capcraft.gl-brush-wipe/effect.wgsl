// Brush Stroke: ported from gl-transitions `BrushWipe.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// A few broad brush strokes sweep across the frame in turn, back and forth, painting in the incoming image with streaky bristle edges and dry, ragged ends
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { strokes: f32, angle: f32, roughness: f32, waviness: f32 }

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


const g_PI: f32 = 3.141592653589793;
fn g_hash(p_in: vec2<f32>) -> f32 {
    var p: vec2<f32> = p_in;
    var p3: vec3<f32> = fract(vec3<f32>(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

fn g_vnoise(p_in: vec2<f32>) -> f32 {
    var p: vec2<f32> = p_in;
    var i: vec2<f32> = floor(p);
    var f: vec2<f32> = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(g_hash(i), g_hash(i + vec2<f32>(1.0, 0.0)), f.x), mix(g_hash(i + vec2<f32>(0.0, 1.0)), g_hash(i + vec2<f32>(1.0, 1.0)), f.x), f.y);
}

fn g_bristles(t_in: f32, u_in: f32, seed_in: f32) -> f32 {
    var t: f32 = t_in;
    var u: f32 = u_in;
    var seed: f32 = seed_in;
    return 0.6 * g_vnoise(vec2<f32>(t * 26.0 + seed, u * 1.3 + seed)) + 0.4 * g_vnoise(vec2<f32>(t * 8.0 - seed, u * 0.7));
}

fn g_stroke(k_in: f32, t_in: f32, u_in: f32, U_in: f32, n_in: f32, h_in: f32) -> vec2<f32> {
    var k: f32 = k_in;
    var t: f32 = t_in;
    var u: f32 = u_in;
    var U: f32 = U_in;
    var n: f32 = n_in;
    var h: f32 = h_in;
    var dir: f32 = select(-1.0, 1.0, ((k) - (2.0) * floor((k) / (2.0))) < 0.5);
    var x: f32 = u * dir;
    var dur: f32 = min(1.0, 1.8 / (n + 0.8));
    var start: f32 = select(0.0, k * (1.0 - dur) / (n - 1.0), n > 1.0);
    var s: f32 = clamp((frame.progress - start) / dur, 0.0, 1.0);
    s = mix(s, s * s * (3.0 - 2.0 * s), 0.7);
    var r: f32 = params.roughness;
    var lag: f32 = (0.15 + 0.6 * r) * h;
    var dry: f32 = (0.1 + 0.9 * r) * h;
    var head: f32 = mix(-U, U + lag + 0.3 * h + 1.15 * dry + 0.01, s);
    var b: f32 = g_bristles(t, k * 3.7, k * 17.0);
    var front: f32 = head - lag * (1.0 - b) - 0.3 * h * t * t;
    var streak: f32 = g_bristles(t * 1.7, x * 2.0 / h, k * 5.0 + 9.0);
    var along: f32 = clamp(((front - x) / (dry + 0.001) - 0.1 - 0.8 * streak) * 6.0, 0.0, 1.0);
    var fringe: f32 = 0.1 + 0.7 * r;
    var e: f32 = (abs(t) - 1.0) / fringe;
    var reach: f32 = 0.5 + 0.5 * g_vnoise(vec2<f32>(x * 2.5 / h, k * 7.0 + (select(0.0, 3.0, t > 0.0))));
    var hair: f32 = clamp(g_bristles(t * 1.4, x * 3.0 / h, k * 11.0 + 3.0) * 2.0 - 0.5, 0.0, 1.0);
    var side: f32 = clamp((reach * hair - e) * 12.0 + 1.0, 0.0, 1.0);
    var cover: f32 = along * side;
    var wet: f32 = (1.0 - clamp((frame.progress - start - dur) / 0.25, 0.0, 1.0)) * min(1.0, (1.0 - frame.progress) * 6.0);
    return vec2<f32>(cover, cover * wet * (g_bristles(t * 2.0, x * 2.0 / h, k) - 0.5));
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var a: f32 = params.angle * g_PI / 180.0;
    var c: f32 = cos(a);
    var sn: f32 = sin(a);
    var q: vec2<f32> = (uv - 0.5) * vec2<f32>(g_ratio(), 1.0);
    var u: f32 = c * q.x + sn * q.y;
    var v: f32 = -sn * q.x + c * q.y;
    var U: f32 = 0.5 * (abs(c) * g_ratio() + abs(sn));
    var V: f32 = 0.5 * (abs(sn) * g_ratio() + abs(c));
    var n: f32 = max(1.0, floor(params.strokes + 0.5));
    var h: f32 = 2.0 * V / n;
    var A: f32 = 0.12 * params.waviness * h;
    var w: f32 = v + A * sin(u * 5.0 / U + v * 2.0 / h + 1.3) + 0.5 * A * sin(u * 11.0 / U - v * 3.0 / h);
    var y: f32 = (V + 1.5 * A - w) / (2.0 * V + 3.0 * A) * n;
    var hh: f32 = (2.0 * V + 3.0 * A) / n;
    var k: f32 = clamp(floor(y), 0.0, n - 1.0);
    var cover: f32 = 0.0;
    var shade: f32 = 0.0;
    for (var i: i32 = -1; i <= 1; i++) {
        var j: f32 = k + f32(i);
        if (j >= 0.0 && j <= n - 1.0) {
            var s: vec2<f32> = g_stroke(j, (y - j - 0.5) * 2.0, u, U, n, hh);
            cover = max(cover, s.x);
            shade = mix(shade, s.y, s.x);
        }
    }
    var from_: vec4<f32> = g_from(uv);
    var to: vec4<f32> = g_to(uv);
    let sw_1 = min(to.xyz * (1.0 + 0.2 * shade), vec3<f32>(1.0));
    to.x = sw_1.x;
    to.y = sw_1.y;
    to.z = sw_1.z;
    return mix(from_, to, cover);
}
