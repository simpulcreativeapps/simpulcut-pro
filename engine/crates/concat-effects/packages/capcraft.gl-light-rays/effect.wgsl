// Light Rays: ported from gl-transitions `LightRays.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// Shafts of light burst from the highlights of the outgoing image and stream outward from a slowly drifting center; at their peak the incoming image takes over and its own rays shrink back into its highlights
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { center_x: f32, center_y: f32, drift: f32, reach: f32, threshold: f32, power: f32, tint: vec4<f32> }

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


const g_TAPS: i32 = 20;
const g_SHAFTS: f32 = 23.0;
const g_PI: f32 = 3.141592653589793;
fn g_hash12(v_in: vec2<f32>) -> f32 {
    var v: vec2<f32> = v_in;
    var v3: vec3<f32> = fract(vec3<f32>(v.xyx) * 0.1031);
    v3 += dot(v3, v3.yzx + 33.33);
    return fract((v3.x + v3.y) * v3.z);
}

fn g_shaftNoise(t_in: f32, n_in: f32, seed_in: f32) -> f32 {
    var t: f32 = t_in;
    var n: f32 = n_in;
    var seed: f32 = seed_in;
    var x: f32 = t * n;
    var i: f32 = floor(x);
    var f: f32 = x - i;
    var a: f32 = g_hash12(vec2<f32>(((i) - (n) * floor((i) / (n))), seed));
    var b: f32 = g_hash12(vec2<f32>(((i + 1.0) - (n) * floor((i + 1.0) / (n))), seed));
    return mix(a, b, f * f * (3.0 - 2.0 * f));
}

fn g_mirror(v_in: vec2<f32>) -> vec2<f32> {
    var v: vec2<f32> = v_in;
    return 1.0 - abs(1.0 - ((v) - (2.0) * floor((v) / (2.0))));
}

fn g_glow(c_in: vec4<f32>, knee_in: f32) -> vec3<f32> {
    var c: vec4<f32> = c_in;
    var knee: f32 = knee_in;
    var lum: f32 = dot(c.xyz, vec3<f32>(0.2126, 0.7152, 0.0722));
    return c.xyz * c.w * smoothstep(knee, knee + 0.2, lum);
}

fn g_light(st_in: vec2<f32>, knee_in: f32, m_in: f32) -> vec3<f32> {
    var st: vec2<f32> = st_in;
    var knee: f32 = knee_in;
    var m: f32 = m_in;
    if (m <= 0.0) {
        return g_glow(g_from(st), knee);
    }
    if (m >= 1.0) {
        return g_glow(g_to(st), knee);
    }
    return mix(g_glow(g_from(st), knee), g_glow(g_to(st), knee), m);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var p: f32 = frame.progress;
    var amount: f32 = select(1.0 - smoothstep(0.5, 1.0, p), smoothstep(0.0, 0.5, p), p < 0.5);
    var peak: f32 = amount * amount * amount;
    var m: f32 = smoothstep(0.46, 0.54, p);
    var fromColor: vec4<f32> = g_from(uv);
    var toColor: vec4<f32> = g_to(uv);
    if (amount <= 0.0) {
        return select(toColor, fromColor, m < 0.5);
    }
    var origin: vec2<f32> = vec2<f32>(params.center_x, params.center_y) + vec2<f32>(params.drift * (p - 0.5), 0.0);
    var len: f32 = params.reach * amount;
    var knee: f32 = mix(params.threshold, 0.75 * params.threshold, peak);
    var jitter: f32 = g_hash12(floor(uv * vec2<f32>(g_ratio(), 1.0) * 997.0));
    var rays: vec3<f32> = vec3<f32>(0.0);
    var total: f32 = 0.0;
    for (var i: i32 = 0; i < g_TAPS; i++) {
        var s: f32 = (f32(i) + jitter) / f32(g_TAPS);
        var w: f32 = exp(-2.0 * s);
        var hue: vec3<f32> = mix(vec3<f32>(1.0), params.tint.xyz, smoothstep(0.0, 0.6, s));
        rays += w * hue * g_light(g_mirror(mix(uv, origin, s * len)), knee, m);
        total += w;
    }
    var d: vec2<f32> = (uv - origin) * vec2<f32>(g_ratio(), 1.0);
    var turn: f32 = select(0.0, atan2(d.y, d.x) / (2.0 * g_PI) + 0.5, length(d) > 1e-6);
    var shafts: f32 = 0.6 * g_shaftNoise(fract(turn + 0.03 * p), g_SHAFTS, 1.0) + 0.4 * g_shaftNoise(fract(turn - 0.05 * p), 2.0 * g_SHAFTS + 1.0, 7.0);
    rays *= mix(1.0, mix(0.2, 1.6, smoothstep(0.15, 0.85, shafts)), smoothstep(0.0, 0.3, length(d)));
    rays *= params.power * amount * (1.0 + 3.0 * peak) / total;
    rays = 0.9 * (1.0 - exp(-rays));
    var c: vec4<f32> = mix(vec4<f32>(fromColor.xyz * fromColor.w, fromColor.w), vec4<f32>(toColor.xyz * toColor.w, toColor.w), m);
    if (c.w <= 0.0) {
        return vec4<f32>(0.0);
    }
    var base: vec3<f32> = min(c.xyz / c.w * (1.0 + 0.2 * peak), vec3<f32>(1.0));
    return vec4<f32>(base + rays - base * rays, c.w);
}
