// Warp Speed: ported from gl-transitions `WarpSpeed.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// The camera jumps to light speed: star streaks shoot out from the center and stretch longer and longer while the outgoing image is pulled into a radial smear, then after a flash the incoming image emerges from the center as the streaks shrink back
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { center_x: f32, center_y: f32, streaks: f32, streak_color: vec4<f32>, strength: f32, flash: f32 }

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
const g_TAPS: i32 = 12;
fn g_hash(p_in: vec2<f32>) -> f32 {
    var p: vec2<f32> = p_in;
    var p3: vec3<f32> = fract(vec3<f32>(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

fn g_stars(a_in: f32, r_in: f32, n_in: f32, layer_in: f32, travel_in: f32, speed_in: f32, reach_in: f32) -> f32 {
    var a: f32 = a_in;
    var r: f32 = r_in;
    var n: f32 = n_in;
    var layer: f32 = layer_in;
    var travel: f32 = travel_in;
    var speed: f32 = speed_in;
    var reach: f32 = reach_in;
    var cell: f32 = floor(a * n);
    var h1: f32 = g_hash(vec2<f32>(cell, layer));
    var h2: f32 = g_hash(vec2<f32>(cell, layer + 17.0));
    var h3: f32 = g_hash(vec2<f32>(cell, layer + 31.0));
    var life: f32 = fract(h1 + travel * (0.6 + 0.8 * h2));
    var head: f32 = reach * (0.05 + 1.05 * pow(life, 1.4));
    var tail: f32 = head * (1.0 - min(0.9, speed * (0.15 + 0.5 * h3)));
    var along: f32 = clamp((r - tail) / max(head - tail, 1e-4), 0.0, 1.0);
    var inside: f32 = step(tail, r) * (1.0 - smoothstep(head - 0.006, head, r));
    var profile: f32 = inside * along * along;
    var f: f32 = fract(a * n);
    var cellWidth: f32 = 2.0 * g_PI * r / n;
    var offset: f32 = 0.3 + 0.4 * h3;
    var across: f32 = (f - offset) * cellWidth;
    var width: f32 = min(0.0014 + 0.002 * r / reach, 0.15 * cellWidth);
    var x: f32 = across * across / (width * width);
    var line: f32 = (exp(-x) + 0.25 * exp(-x / 9.0)) * smoothstep(0.0, 0.2, min(f, 1.0 - f));
    var fade: f32 = smoothstep(0.0, 0.2, life) * (1.0 - smoothstep(0.9, 1.0, life));
    return profile * line * fade * (0.4 + 0.6 * h2) * step(0.25, g_hash(vec2<f32>(cell, layer + 43.0)));
}

fn g_smear(uv_in: vec2<f32>, k_in: f32, b_in: f32, jitter_in: f32, incoming_in: bool) -> vec4<f32> {
    var uv: vec2<f32> = uv_in;
    var k: f32 = k_in;
    var b: f32 = b_in;
    var jitter: f32 = jitter_in;
    var incoming: bool = incoming_in;
    if (b <= 0.0 && k >= 1.0) {
        var c: vec4<f32> = select(g_from(uv), g_to(uv), incoming);
        return vec4<f32>(c.xyz * c.w, c.w);
    }
    var sum: vec4<f32> = vec4<f32>(0.0);
    for (var i: i32 = 0; i < g_TAPS; i++) {
        var s: f32 = k * (1.0 - b * (f32(i) + jitter) / f32(g_TAPS));
        var q: vec2<f32> = vec2<f32>(params.center_x, params.center_y) + (uv - vec2<f32>(params.center_x, params.center_y)) * s;
        var c: vec4<f32> = select(g_from(q), g_to(q), incoming);
        sum += vec4<f32>(c.xyz * c.w, c.w);
    }
    return sum / f32(g_TAPS);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var p: f32 = frame.progress;
    var aspect: vec2<f32> = vec2<f32>(g_ratio(), 1.0);
    var d: vec2<f32> = (uv - vec2<f32>(params.center_x, params.center_y)) * aspect;
    var r: f32 = length(d);
    var a: f32 = atan2(d.y, d.x + 1e-6) / (2.0 * g_PI) + 0.5;
    var far: vec2<f32> = max(vec2<f32>(params.center_x, params.center_y), 1.0 - vec2<f32>(params.center_x, params.center_y)) * aspect;
    var reach: f32 = length(far);
    var speed: f32 = sin(g_PI * p);
    speed *= speed;
    var travel: f32 = 3.0 * (p - sin(2.0 * g_PI * p) / (2.0 * g_PI));
    var jitter: f32 = g_hash(floor(uv * aspect * 997.0));
    var goOut: f32 = smoothstep(0.0, 0.55, p);
    var goIn: f32 = 1.0 - smoothstep(0.45, 1.0, p);
    var soft: f32 = 0.35 * reach;
    var edge: f32 = mix(-soft, reach + soft, smoothstep(0.42, 0.78, p));
    var m: f32 = 1.0 - smoothstep(edge - soft, edge, r);
    var before: vec4<f32> = vec4<f32>(0.0);
    var after: vec4<f32> = vec4<f32>(0.0);
    if (m < 1.0) {
        before = g_smear(uv, 1.0 - 0.3 * params.strength * goOut * goOut, 0.6 * params.strength * goOut, jitter, false);
    }
    if (m > 0.0) {
        after = g_smear(uv, 1.0 - 0.3 * params.strength * goIn * goIn, 0.6 * params.strength * goIn, jitter, true);
    }
    var c: vec4<f32> = mix(before, after, m);
    var dark: f32 = select(speed * speed * speed, speed, p < 0.5);
    let sw_1 = c.xyz * (1.0 - 0.65 * (0.5 + 0.5 * params.strength) * dark);
    c.x = sw_1.x;
    c.y = sw_1.y;
    c.z = sw_1.z;
    var n: f32 = max(floor(params.streaks), 1.0);
    var len: f32 = speed * (0.5 + 1.5 * params.strength);
    var s: f32 = g_stars(a, r, n, 1.0, travel, len, reach);
    s += g_stars(fract(a + 0.37), r, max(floor(n * 0.71), 1.0), 2.0, travel * 1.3, len, reach);
    var core: f32 = r / (0.35 * reach);
    var peak: f32 = (p - 0.5) * 9.0;
    var glow: f32 = params.flash * exp(-peak * peak) * speed * (0.35 + 0.9 * exp(-core * core));
    var light: vec3<f32> = params.streak_color.xyz * params.streak_color.w * (2.2 * s * speed + glow);
    return select(vec4<f32>(0.0), vec4<f32>(clamp(c.xyz / c.w + light, vec3<f32>(0.0), vec3<f32>(1.0)), c.w), c.w > 0.0);
}
