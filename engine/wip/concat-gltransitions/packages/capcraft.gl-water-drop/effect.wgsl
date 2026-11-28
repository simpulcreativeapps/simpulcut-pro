// Water Drop: ported from gl-transitions `WaterDrop.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: Paweł Płóciennik. Licence: MIT; see THIRD_PARTY_NOTICES.
// A drop falls into the image like into still water: round ripples spread out from where it hits, bending the image with glints on their slopes, the incoming image shows up inside the leading ripple, and the water calms down
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { amplitude: f32, speed: f32, center_x: f32, center_y: f32, refraction: f32, highlight: f32 }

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


fn g_mirror(v_in: vec2<f32>) -> vec2<f32> {
    var v: vec2<f32> = v_in;
    return 1.0 - abs(1.0 - ((v) - (2.0) * floor((v) / (2.0))));
}

fn g_wave(s_in: f32, k_in: f32, lambda_in: f32, t_in: f32) -> f32 {
    var s: f32 = s_in;
    var k: f32 = k_in;
    var lambda: f32 = lambda_in;
    var t: f32 = t_in;
    var env: f32 = smoothstep(-0.3 * lambda, 0.6 * lambda, s) * exp(-s / (3.5 * lambda));
    return env * sin(k * s + params.speed * t);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var k: f32 = 2.0 * max(params.amplitude, 1.0);
    var lambda: f32 = 6.2831853 / k;
    var q: vec2<f32> = (uv - vec2<f32>(params.center_x, params.center_y)) * vec2<f32>(g_ratio(), 1.0);
    var r: f32 = length(q);
    var dir: vec2<f32> = select(vec2<f32>(0.0), q / r, r > 0.0);
    var far: vec2<f32> = max(vec2<f32>(params.center_x, params.center_y), 1.0 - vec2<f32>(params.center_x, params.center_y)) * vec2<f32>(g_ratio(), 1.0);
    var R: f32 = length(far);
    var edge: f32 = 0.35 * lambda;
    var soft: f32 = 0.1 * lambda;
    var t: f32 = frame.progress;
    var e: f32 = mix(t, 1.0 - (1.0 - t) * (1.0 - t), 0.4);
    var front: f32 = mix(-0.3 * lambda, R + edge + soft + 0.01, e);
    var s: f32 = front - r;
    var calm: f32 = 1.0 - smoothstep(0.55, 1.0, t);
    calm *= calm;
    var d: f32 = 0.02 * lambda;
    var r0: f32 = max(r - d, 0.0);
    var slope: f32 = calm * (g_wave(front - r - d, k, lambda, t) - g_wave(front - r0, k, lambda, t)) / ((r + d - r0) * k);
    var offset: vec2<f32> = dir * slope * params.refraction / vec2<f32>(g_ratio(), 1.0);
    var ca: vec4<f32> = g_from(g_mirror(uv - offset));
    var cb: vec4<f32> = g_to(g_mirror(uv - offset));
    var m: f32 = smoothstep(edge - soft, edge + soft, s);
    var c: vec4<f32> = mix(vec4<f32>(ca.xyz * ca.w, ca.w), vec4<f32>(cb.xyz * cb.w, cb.w), m);
    var h: f32 = calm * g_wave(s, k, lambda, t);
    var lit: f32 = -dot(dir, normalize(vec2<f32>(-0.6, 0.8))) * slope;
    var glint: f32 = params.highlight * (0.2 * h + 0.6 * smoothstep(0.2, 0.9, lit) - 0.3 * smoothstep(0.2, 0.9, -lit));
    let sw_1 = clamp(c.xyz + glint * c.w, vec3<f32>(0.0), vec3<f32>(c.w));
    c.x = sw_1.x;
    c.y = sw_1.y;
    c.z = sw_1.z;
    return select(vec4<f32>(0.0), vec4<f32>(c.xyz / c.w, c.w), c.w > 0.0);
}
