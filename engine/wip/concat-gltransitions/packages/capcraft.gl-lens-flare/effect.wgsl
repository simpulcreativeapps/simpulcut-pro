// Lens Flare: ported from gl-transitions `LensFlare.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// A bright light sweeps across the frame and flares the lens: a long thin horizontal streak, a glowing core and a trail of colored ghost reflections; at its peak the incoming image spreads out from the light under its glare
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { angle: f32, height: f32, power: f32, color: vec4<f32> }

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


const g_BLOOM_TAPS: i32 = 12;
const g_GHOSTS: i32 = 6;
fn g_mirror(v_in: vec2<f32>) -> vec2<f32> {
    var v: vec2<f32> = v_in;
    return 1.0 - abs(1.0 - ((v) - (2.0) * floor((v) / (2.0))));
}

fn g_premultiplied(c_in: vec4<f32>) -> vec4<f32> {
    var c: vec4<f32> = c_in;
    return vec4<f32>(c.xyz * c.w, c.w);
}

fn g_frame(st_in: vec2<f32>, m_in: f32) -> vec4<f32> {
    var st: vec2<f32> = st_in;
    var m: f32 = m_in;
    if (m <= 0.0) {
        return g_premultiplied(g_from(st));
    }
    if (m >= 1.0) {
        return g_premultiplied(g_to(st));
    }
    return mix(g_premultiplied(g_from(st)), g_premultiplied(g_to(st)), m);
}

fn g_highlight(c_in: vec4<f32>) -> vec3<f32> {
    var c: vec4<f32> = c_in;
    var lum: f32 = dot(c.xyz, vec3<f32>(0.2126, 0.7152, 0.0722));
    return c.xyz * smoothstep(0.55, 0.95, lum);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var p: f32 = frame.progress;
    var env: f32 = 4.0 * p * (1.0 - p);
    var peak: f32 = pow(env, 24.0);
    var aspect: vec2<f32> = vec2<f32>(g_ratio(), 1.0);
    var q: vec2<f32> = (uv - 0.5) * aspect;
    var r: f32 = radians(params.angle);
    var dir: vec2<f32> = vec2<f32>(cos(r), -sin(r));
    var normal: vec2<f32> = vec2<f32>(-dir.y, dir.x);
    var t: f32 = p - 0.5;
    var travel: f32 = 0.5 * (abs(dir.x) * g_ratio() + abs(dir.y)) + 0.3;
    var along: f32 = travel * (2.0 * t) * (0.55 + 1.8 * t * t);
    var src: vec2<f32> = dir * along + normal * params.height;
    var d: vec2<f32> = q - src;
    var dist: f32 = length(d);
    var k: f32 = params.power * env;
    var cut: f32 = mix(0.2, 0.06, clamp(params.power, 0.0, 1.0));
    var s: f32 = clamp((p - 0.5 + cut) / (2.0 * cut), 0.0, 1.0);
    var soft: f32 = 0.3;
    var reach: f32 = 0.5 * length(aspect) + length(src) + soft;
    var front: f32 = s * (reach + soft);
    var m: f32 = smoothstep(front, front - soft, dist);
    var base: vec4<f32> = g_frame(uv, m);
    var ax: f32 = abs(d.x);
    var ay: f32 = abs(d.y);
    var thin: f32 = exp(-ay * 140.0) * exp(-ax * 0.7);
    var wide: f32 = exp(-ay * 30.0) * exp(-ax * 1.6);
    var tint: vec3<f32> = params.color.xyz;
    var streak: vec3<f32> = (thin * mix(vec3<f32>(1.0), tint, smoothstep(0.0, 0.3, ax)) + 0.5 * wide * tint) * 3.0;
    var core: vec3<f32> = vec3<f32>(1.0, 0.97, 0.92) * exp(-dist * dist * 600.0) * 3.0 + mix(vec3<f32>(1.0), tint, 0.5) * exp(-dist * 7.0) * 0.6;
    var ghosts: vec3<f32> = vec3<f32>(0.0);
    for (var i: i32 = 0; i < g_GHOSTS; i++) {
        var fi: f32 = f32(i);
        var f: f32 = -0.45 + 0.42 * fi + 0.08 * sin(fi * 2.3);
        var g: vec2<f32> = -src * f;
        var size: f32 = 0.025 + 0.06 * fract(fi * 0.618 + 0.2);
        var gd: f32 = length(q - g) / size;
        var disc: f32 = smoothstep(1.0, 0.8, gd) * (0.35 + 0.65 * smoothstep(0.4, 0.95, gd));
        var hue: vec3<f32> = mix(tint, vec3<f32>(1.0, 0.65, 0.35), fract(fi * 0.53));
        hue = mix(hue, vec3<f32>(0.5, 1.0, 0.6), step(4.5, fi) * 0.6);
        ghosts += disc * hue * 0.45;
    }
    var bloom: vec3<f32> = vec3<f32>(0.0);
    if (peak > 1e-3) {
        var radius: f32 = 0.06 * env;
        for (var i: i32 = 0; i < g_BLOOM_TAPS; i++) {
            var fi: f32 = f32(i);
            var a: f32 = fi * 2.39996;
            var rr: f32 = radius * sqrt((fi + 0.5) / f32(g_BLOOM_TAPS));
            var o: vec2<f32> = vec2<f32>(cos(a), sin(a)) * rr / aspect;
            bloom += g_highlight(g_frame(g_mirror(uv + o), m));
        }
        bloom /= f32(g_BLOOM_TAPS);
    }
    var glare: vec3<f32> = mix(vec3<f32>(1.0), tint, 0.5) * peak * (0.45 + 2.2 * exp(-dist * 3.0));
    var light: vec3<f32> = k * (streak + core + ghosts) + params.power * (bloom * 2.5 * peak + glare);
    light = 1.0 - exp(-light);
    var c: vec3<f32> = base.xyz + light * base.w - base.xyz * light;
    if (base.w <= 0.0) {
        return vec4<f32>(0.0);
    }
    return vec4<f32>(clamp(c / base.w, vec3<f32>(0.0), vec3<f32>(1.0)), base.w);
}
