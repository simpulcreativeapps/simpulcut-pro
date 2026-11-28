// Tunnel: ported from gl-transitions `Tunnel.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// The camera flies down a tunnel lined with the outgoing image toward the incoming one, which opens at its far end and grows to fill the frame
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { speed: f32, twist: f32 }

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


fn g_rotate(v_in: vec2<f32>, a_in: f32) -> vec2<f32> {
    var v: vec2<f32> = v_in;
    var a: f32 = a_in;
    var c: f32 = cos(a);
    var s: f32 = sin(a);
    return vec2<f32>(c * v.x - s * v.y, s * v.x + c * v.y);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var aspect: vec2<f32> = vec2<f32>(g_ratio(), 1.0);
    var c: vec2<f32> = (uv - 0.5) * aspect;
    var r: f32 = length(c);
    var R: f32 = length(0.5 * aspect);
    var far: f32 = 1.0 + params.speed;
    var e: f32 = mix(frame.progress, frame.progress * frame.progress * (3.0 - 2.0 * frame.progress), 0.7);
    var d: f32 = pow(far, 1.0 - e);
    var t: f32 = far - d;
    var k: f32 = select(R / (R + t * r), d / far, r * d < R);
    var a: f32 = params.twist * min(t * r / R, t / d);
    var walls: vec4<f32> = g_from(0.5 + g_rotate(c * k, a) / aspect);
    let sw_1 = walls.xyz * (0.4 + 0.6 * sqrt(k));
    walls.x = sw_1.x;
    walls.y = sw_1.y;
    walls.z = sw_1.z;
    var open: f32 = smoothstep(0.0, 0.6, frame.progress);
    var q: vec2<f32> = 0.5 + (uv - 0.5) * d / max(open, 1e-4);
    var inside: vec2<f32> = step(vec2<f32>(0.0), q) * step(q, vec2<f32>(1.0));
    return mix(walls, g_to(q), inside.x * inside.y * step(r * d, R));
}
