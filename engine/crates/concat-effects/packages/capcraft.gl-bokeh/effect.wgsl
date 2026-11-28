// Bokeh: ported from gl-transitions `BokehDissolve.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// The image falls out of focus like a camera lens, its highlights swelling into large bright bokeh discs, and the incoming image sharpens back out of its own bokeh
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { radius: f32, blades: f32, threshold: f32, power: f32 }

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
const g_TAPS: i32 = 16;
fn g_mirror(v_in: vec2<f32>) -> vec2<f32> {
    var v: vec2<f32> = v_in;
    return 1.0 - abs(1.0 - ((v) - (2.0) * floor((v) / (2.0))));
}

fn g_hash12(p_in: vec2<f32>) -> f32 {
    var p: vec2<f32> = p_in;
    var p3: vec3<f32> = fract(vec3<f32>(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

fn g_highlight(c_in: vec4<f32>, t_in: f32) -> f32 {
    var c: vec4<f32> = c_in;
    var t: f32 = t_in;
    var lum: f32 = dot(c.xyz, vec3<f32>(0.2126, 0.7152, 0.0722));
    if (t >= 1.0) {
        return 0.0;
    }
    var h: f32 = smoothstep(t, 1.0, lum);
    return h * h * c.w;
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var t: f32 = 1.0 - abs(2.0 * frame.progress - 1.0);
    var k: f32 = t * t * (3.0 - 2.0 * t);
    var w: f32 = smoothstep(0.35, 0.65, frame.progress);
    var r: f32 = params.radius * k;
    var boost: f32 = 12.0 * params.power * k;
    var n: f32 = select(0.0, f32(i32(params.blades)), i32(params.blades) >= 3);
    var sector: f32 = select(1.0, 2.0 * g_PI / n, n > 0.0);
    var apothem: f32 = cos(0.5 * sector);
    var cell: vec2<f32> = floor(uv * vec2<f32>(g_ratio(), 1.0) * 997.0);
    var spin: f32 = 2.0 * g_PI * g_hash12(cell);
    var jitter: f32 = g_hash12(cell + 17.0);
    var useFrom: bool = w < 1.0;
    var useTo: bool = w > 0.0;
    var s0: vec4<f32> = vec4<f32>(0.0);
    var s1: vec4<f32> = vec4<f32>(0.0);
    var t0: f32 = 0.0;
    var t1: f32 = 0.0;
    var l0: vec3<f32> = vec3<f32>(0.0);
    var l1: vec3<f32> = vec3<f32>(0.0);
    if (useFrom) {
        var c: vec4<f32> = g_from(uv);
        var h: f32 = g_highlight(c, params.threshold);
        var wt: f32 = 1.0 + boost * h;
        s0 = wt * vec4<f32>(c.xyz * c.w, c.w);
        t0 = wt;
        l0 = h * c.xyz;
    }
    if (useTo) {
        var c: vec4<f32> = g_to(uv);
        var h: f32 = g_highlight(c, params.threshold);
        var wt: f32 = 1.0 + boost * h;
        s1 = wt * vec4<f32>(c.xyz * c.w, c.w);
        t1 = wt;
        l1 = h * c.xyz;
    }
    for (var i: i32 = 0; i < g_TAPS; i++) {
        var fi: f32 = f32(i);
        var a: f32 = fi * 2.39996323 + spin;
        var d: f32 = sqrt((fi + jitter) / f32(g_TAPS));
        if (n > 0.0) {
            var s: f32 = ((a) - (sector) * floor((a) / (sector))) - 0.5 * sector;
            d *= apothem / cos(s);
        }
        var st: vec2<f32> = g_mirror(uv + r * d * vec2<f32>(cos(a) / g_ratio(), sin(a)));
        if (useFrom) {
            var c: vec4<f32> = g_from(st);
            var h: f32 = g_highlight(c, params.threshold);
            var wt: f32 = 1.0 + boost * h;
            s0 += wt * vec4<f32>(c.xyz * c.w, c.w);
            t0 += wt;
            l0 += h * c.xyz;
        }
        if (useTo) {
            var c: vec4<f32> = g_to(st);
            var h: f32 = g_highlight(c, params.threshold);
            var wt: f32 = 1.0 + boost * h;
            s1 += wt * vec4<f32>(c.xyz * c.w, c.w);
            t1 += wt;
            l1 += h * c.xyz;
        }
    }
    var b: vec4<f32> = mix(select(vec4<f32>(0.0), s0 / t0, useFrom), select(vec4<f32>(0.0), s1 / t1, useTo), w);
    if (b.w <= 0.0) {
        return vec4<f32>(0.0);
    }
    var rgb: vec3<f32> = b.xyz / b.w;
    var light: vec3<f32> = mix(l0, l1, w) * (params.power * k * 4.0 / f32(g_TAPS + 1));
    rgb = 1.0 - (1.0 - clamp(rgb, vec3<f32>(0.0), vec3<f32>(1.0))) * exp(-light);
    return vec4<f32>(rgb, b.w);
}
