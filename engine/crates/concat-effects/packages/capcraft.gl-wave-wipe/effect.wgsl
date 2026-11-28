// Ocean Wave: ported from gl-transitions `WaveWipe.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// A breaking wave crashes across the frame, its lip curling over in front of its face and throwing foam and spray ahead, its shadow darkening the outgoing image; the incoming image is left behind it, tinted and bent by the water, clearing as the wave passes
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { direction_x: f32, direction_y: f32, curl: f32, foam: f32, refraction: f32, water: vec4<f32>, foam_color: vec4<f32> }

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
const g_AA: f32 = 0.002;
const g_TRAIL: f32 = 0.35;
const g_BAND: f32 = 0.4;
const g_REACH: f32 = 0.25;
fn g_hash12(v_in: vec2<f32>) -> f32 {
    var v: vec2<f32> = v_in;
    var v3: vec3<f32> = fract(vec3<f32>(v.xyx) * 0.1031);
    v3 += dot(v3, v3.yzx + 33.33);
    return fract((v3.x + v3.y) * v3.z);
}

fn g_vnoise(v_in: vec2<f32>) -> f32 {
    var v: vec2<f32> = v_in;
    var i: vec2<f32> = floor(v);
    var f: vec2<f32> = fract(v);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(g_hash12(i), g_hash12(i + vec2<f32>(1.0, 0.0)), f.x), mix(g_hash12(i + vec2<f32>(0.0, 1.0)), g_hash12(i + vec2<f32>(1.0, 1.0)), f.x), f.y);
}

fn g_mirror(v_in: vec2<f32>) -> vec2<f32> {
    var v: vec2<f32> = v_in;
    return 1.0 - abs(1.0 - ((v) - (2.0) * floor((v) / (2.0))));
}

fn g_droplets(q_in: vec2<f32>, cell_in: f32, density_in: f32, seed_in: f32) -> f32 {
    var q: vec2<f32> = q_in;
    var cell: f32 = cell_in;
    var density: f32 = density_in;
    var seed: f32 = seed_in;
    var g: vec2<f32> = q / cell;
    var id: vec2<f32> = floor(g);
    if (g_hash12(id + seed) >= density) {
        return 0.0;
    }
    var r: f32 = 0.1 + 0.2 * g_hash12(id + seed + 4.7);
    var c: vec2<f32> = id + 0.5 + (0.45 - r) * (vec2<f32>(g_hash12(id + seed + 1.3), g_hash12(id + seed + 8.1)) * 2.0 - 1.0);
    var px: f32 = g_AA / cell;
    return 1.0 - smoothstep(r - px, r + px, length(g - c));
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var t: f32 = frame.progress;
    var dir: vec2<f32> = select(vec2<f32>(1.0, 0.0), normalize(vec2<f32>(params.direction_x, params.direction_y)), length(vec2<f32>(params.direction_x, params.direction_y)) > 0.0);
    var up: vec2<f32> = vec2<f32>(-dir.y, dir.x);
    if (up.y < 0.0 || (up.y == 0.0 && up.x > 0.0)) {
        up = -up;
    }
    var e: f32 = 0.5 * (abs(dir.x) * g_ratio() + abs(dir.y));
    var w: f32 = 0.5 * (abs(up.x) * g_ratio() + abs(up.y));
    var p: vec2<f32> = (uv - 0.5) * vec2<f32>(g_ratio(), 1.0) / (2.0 * w);
    var q: vec2<f32> = vec2<f32>(dot(p, dir), dot(p, up) + 0.5);
    var E: f32 = e / (2.0 * w);
    var R: f32 = max(params.curl, 0.01);
    var Rb: f32 = 0.5 * R;
    var tipAngle: f32 = g_PI * (0.08 - 0.5 * smoothstep(0.0, 0.85, t));
    var travel: f32 = mix(t, t * t * (3.0 - 2.0 * t), 0.25);
    var C: vec2<f32> = vec2<f32>(mix(-E - R - g_REACH, E + Rb + g_TRAIL + g_BAND, travel), 1.02 - R);
    var d: vec2<f32> = q - C;
    if (d.x == 0.0) {
        d.x = 1e-6;
    }
    var r: f32 = length(d);
    var ang: f32 = atan2(d.y, d.x);
    var k: f32 = clamp((ang - tipAngle) / (g_PI - tipAngle), 0.0, 1.0);
    var rIn: f32 = R - (R - Rb) * (1.0 - (1.0 - k) * (1.0 - k));
    var curled: bool = ang >= tipAngle;
    var s: f32 = 1.0 - clamp(q.y / C.y, 0.0, 1.0);
    var face: f32 = C.x - Rb - g_TRAIL * s * s;
    var behind: f32 = face - q.x;
    var wet: f32;
    if (curled) {
        wet = smoothstep(-g_AA, g_AA, r - rIn) * (select(1.0 - smoothstep(-g_AA, g_AA, r - R), 1.0, ang > 0.5 * g_PI));
    } else {
        wet = smoothstep(-g_AA, g_AA, behind);
    }
    var lip: f32 = select(0.0, 1.0 - smoothstep(0.5 * g_PI - 0.3, 0.5 * g_PI + 0.5, ang), curled);
    var n: f32 = g_vnoise(q * vec2<f32>(14.0, 10.0) + vec2<f32>(-9.0 * t, 3.0 * t));
    var a: vec4<f32> = g_from(uv);
    var gap: f32 = max(min(r - R, -behind), 0.0);
    var shade: f32 = 0.55 * exp(-gap / 0.1) * (1.0 - smoothstep(0.0, g_REACH, gap)) * smoothstep(0.0, 0.6, q.y) * (1.0 - smoothstep(C.y + 0.2 * R, C.y + 1.1 * R, q.y));
    shade += 0.25 * (1.0 - smoothstep(0.0, R, r));
    let sw_1 = a.xyz * (1.0 - shade);
    a.x = sw_1.x;
    a.y = sw_1.y;
    a.z = sw_1.z;
    var fwd: f32 = max(r - R, 0.0);
    var zone: f32 = smoothstep(tipAngle - 0.4, tipAngle + 0.2, ang) * (1.0 - smoothstep(0.0, g_REACH, fwd)) * step(0.0, r - R);
    var sq: vec2<f32> = (d - t * vec2<f32>(0.5, -0.25)) * vec2<f32>(0.55, 1.0);
    var thin: f32 = exp(-fwd / 0.12);
    var spray: f32 = g_droplets(sq, 0.02, params.foam * thin, 1.0) + 0.6 * g_droplets(sq * 1.6 + 3.1, 0.02, params.foam * thin, 7.0);
    var mist: f32 = params.foam * n * n * exp(-fwd / 0.06) * (1.0 - smoothstep(0.0, g_REACH, fwd)) * smoothstep(-g_AA, g_AA, r - R) * smoothstep(tipAngle, tipAngle + 0.3, ang);
    let sw_2 = mix(a.xyz, params.foam_color.xyz, params.foam_color.w * clamp(spray * zone + mist, 0.0, 1.0));
    a.x = sw_2.x;
    a.y = sw_2.y;
    a.z = sw_2.z;
    var band: f32 = max(1.0 - smoothstep(0.05, g_BAND, behind), lip);
    var bend: f32 = params.refraction * band * band;
    var off: vec2<f32> = bend * (dir * sin(17.0 * q.y + 2.0 * sin(9.0 * q.x) - 6.0 * t) + up * cos(13.0 * q.x - 5.0 * t));
    var b: vec4<f32> = g_to(g_mirror(uv + off * 2.0 * w / vec2<f32>(g_ratio(), 1.0)));
    var luma: f32 = dot(b.xyz, vec3<f32>(0.299, 0.587, 0.114));
    var tinted: vec3<f32> = params.water.xyz * (0.4 + 0.9 * luma) * (1.0 + 0.6 * q.y);
    tinted += 0.18 * lip * (1.0 - k) * vec3<f32>(0.5, 1.0, 0.9);
    tinted *= 1.0 - 0.35 * lip * (1.0 - smoothstep(0.0, 0.06, r - rIn));
    tinted += 0.35 * (select(1.0 - smoothstep(0.0, 0.015, behind), k * (1.0 - smoothstep(0.0, 0.015, r - rIn)), curled)) * vec3<f32>(0.7, 0.95, 1.0);
    let sw_3 = mix(b.xyz, tinted, params.water.w * band);
    b.x = sw_3.x;
    b.y = sw_3.y;
    b.z = sw_3.z;
    var crest: f32 = select(0.0, (1.0 - smoothstep(0.01, 0.02 + 0.12 * n, abs(R - r))) * smoothstep(tipAngle, tipAngle + 0.4, ang) * (1.0 - smoothstep(0.5 * g_PI + 0.2, 0.5 * g_PI + 0.8, ang)), curled);
    var churn: f32 = (1.0 - smoothstep(0.0, 0.15 + 0.1 * n, q.y)) * (1.0 - smoothstep(0.0, 0.3, abs(behind))) * smoothstep(0.3, 0.7, n);
    let sw_4 = mix(b.xyz, params.foam_color.xyz, params.foam_color.w * clamp(params.foam * 1.5 * (crest + churn), 0.0, 1.0));
    b.x = sw_4.x;
    b.y = sw_4.y;
    b.z = sw_4.z;
    var c: vec4<f32> = mix(vec4<f32>(a.xyz * a.w, a.w), vec4<f32>(b.xyz * b.w, b.w), wet);
    return select(vec4<f32>(0.0), vec4<f32>(c.xyz / c.w, c.w), c.w > 0.0);
}
