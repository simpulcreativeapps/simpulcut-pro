// VHS Tracking: ported from gl-transitions `VhsTracking.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// Tape-tracking bands of white snow roll down the frame, tearing the lines around them, with smeared color, wobbling lines, a jittering strip at the bottom and a dropout flash, as the incoming image is recorded over the outgoing one under the densest band
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { bands: f32, noise: f32, bleed: f32, wobble: f32 }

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


const g_LINES: f32 = 220.0;
const g_FRAMES: f32 = 40.0;
const g_BAND: f32 = 0.11;
const g_STRIP: f32 = 0.06;
const g_TAPS: i32 = 6;
fn g_hash12(v_in: vec2<f32>) -> f32 {
    var v: vec2<f32> = v_in;
    var v3: vec3<f32> = fract(vec3<f32>(v.xyx) * 0.1031);
    v3 += dot(v3, v3.yzx + 33.33);
    return fract((v3.x + v3.y) * v3.z);
}

fn g_mirror(v_in: vec2<f32>) -> vec2<f32> {
    var v: vec2<f32> = v_in;
    return 1.0 - abs(1.0 - ((v) - (2.0) * floor((v) / (2.0))));
}

fn g_tape(p_in: vec2<f32>, fresh_in: bool) -> vec4<f32> {
    var p: vec2<f32> = p_in;
    var fresh: bool = fresh_in;
    p = g_mirror(p);
    var c: vec4<f32> = select(g_from(p), g_to(p), fresh);
    return vec4<f32>(c.xyz * c.w, c.w);
}

fn g_luma(c_in: vec3<f32>) -> f32 {
    var c: vec3<f32> = c_in;
    return dot(c, vec3<f32>(0.299, 0.587, 0.114));
}

fn g_bandDensity(y_in: f32, c_in: f32, w_in: f32, jitter_in: f32) -> f32 {
    var y: f32 = y_in;
    var c: f32 = c_in;
    var w: f32 = w_in;
    var jitter: f32 = jitter_in;
    var d: f32 = abs(y - c) / w + 0.35 * jitter;
    return 1.0 - smoothstep(0.0, 1.0, d);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var h: f32 = clamp(2.5 * (1.0 - abs(2.0 * frame.progress - 1.0)), 0.0, 1.0);
    var env: f32 = h * h * (3.0 - 2.0 * h);
    var f: f32 = clamp(1.0 - abs(frame.progress - 0.5) / 0.04, 0.0, 1.0);
    var flash: f32 = f * f * (3.0 - 2.0 * f);
    var frame_: f32 = floor(frame.progress * g_FRAMES);
    var line: f32 = floor(uv.y * g_LINES);
    var jitter: f32 = g_hash12(vec2<f32>(line, frame_ + 7.0)) - 0.5;
    var c0: f32 = mix(1.0 + 1.2 * g_BAND, -1.2 * g_BAND, frame.progress);
    var fresh: bool = uv.y > c0 + 0.8 * g_BAND * jitter;
    var dens: f32 = g_bandDensity(uv.y, c0, g_BAND, jitter);
    var tear: f32 = 1.0 - smoothstep(0.0, 1.0, abs(uv.y - c0) / (2.5 * g_BAND));
    for (var i: i32 = 1; i < 4; i++) {
        if (i < i32(params.bands)) {
            var k: f32 = f32(i);
            var w: f32 = g_BAND * (0.35 + 0.2 * g_hash12(vec2<f32>(k, 3.0)));
            var speed: f32 = 1.3 + 0.9 * k;
            var cy: f32 = -w + (1.0 + 2.0 * w) * fract(g_hash12(vec2<f32>(k, 5.0)) - speed * frame.progress);
            dens = max(dens, 0.6 * g_bandDensity(uv.y, cy, w, jitter));
            tear = max(tear, 0.5 * (1.0 - smoothstep(0.0, 1.0, abs(uv.y - cy) / (2.5 * w))));
        }
    }
    dens *= env;
    tear *= env;
    var rowTear: f32 = g_hash12(vec2<f32>(floor(uv.y * g_LINES * 0.5), frame_ + 31.0)) - 0.5;
    var dx: f32 = params.wobble * env * (0.006 * sin(uv.y * 7.0 + frame.progress * 23.0) + 0.004 * jitter);
    dx += (0.3 + 0.7 * params.noise) * tear * 0.18 * rowTear;
    var strip: f32 = env * (1.0 - smoothstep(0.0, g_STRIP, uv.y));
    dx += strip * (0.03 + 0.06 * (1.0 - uv.y / g_STRIP)) * (0.6 + 0.8 * g_hash12(vec2<f32>(frame_, 41.0)));
    var q: vec2<f32> = vec2<f32>(uv.x + dx, uv.y);
    var c: vec4<f32> = g_tape(q, fresh);
    if (c.w <= 0.0) {
        return vec4<f32>(0.0);
    }
    var len: f32 = params.bleed * (0.02 + 0.05 * dens) * env;
    var avg: vec4<f32> = c;
    if (len > 0.0) {
        avg = vec4<f32>(0.0);
        for (var i: i32 = 0; i < g_TAPS; i++) {
            var u: f32 = (f32(i) + 0.5) / f32(g_TAPS);
            avg += g_tape(q - vec2<f32>(len * (0.4 + u), 0.0), fresh);
        }
        avg /= f32(g_TAPS);
    }
    var chroma: vec3<f32> = (avg.xyz - g_luma(avg.xyz)) / max(avg.w, 1e-5);
    var rgb: vec3<f32> = g_luma(c.xyz) + chroma * c.w;
    rgb = mix(rgb, vec3<f32>(g_luma(rgb)), 0.6 * dens);
    var cell: vec2<f32> = vec2<f32>(floor(uv.x * g_LINES * 0.3 * g_ratio() + 40.0 * jitter), line);
    var n: f32 = g_hash12(cell + frame_ * vec2<f32>(37.0, 17.0));
    var amount: f32 = clamp(params.noise * max(1.3 * dens, 0.8 * strip) + 0.35 * flash, 0.0, 1.0);
    var snow: f32 = select(0.0, smoothstep(1.0 - amount, 1.0 - 0.6 * amount, n), amount > 0.0);
    snow *= 0.55 + 0.45 * g_hash12(cell.yx + frame_);
    var g: f32 = g_hash12(vec2<f32>(floor(uv.x * g_LINES * g_ratio()), line) + frame_ * vec2<f32>(13.0, 29.0));
    snow = max(snow, select(0.0, 0.7 * smoothstep(1.0 - 0.4 * amount, 1.0, g), amount > 0.0));
    var dark: f32 = select(0.0, min(10.0 * amount, 1.0), g < 0.1 * amount);
    var group: f32 = floor(uv.y * g_LINES / 3.0);
    var drop: f32 = step(1.0 - 0.15 * flash, g_hash12(vec2<f32>(group, floor(uv.x * 6.0 + 5.0 * g_hash12(vec2<f32>(group, frame_))) + frame_ * 7.0)));
    rgb *= 1.0 - 0.5 * dark;
    snow *= min(10.0 * amount, 1.0);
    rgb += (clamp(snow + drop + 0.12 * flash, 0.0, 1.0)) * (c.w - rgb);
    return vec4<f32>(clamp(rgb / c.w, vec3<f32>(0.0), vec3<f32>(1.0)), c.w);
}
