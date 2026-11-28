// Curved Wipe: ported from gl-transitions `CurvedWipe.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// The outgoing image is pulled away by its middle: the wipe edge bulges into a smooth curve that leads the way, then flattens as it reaches the far side
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { direction_x: f32, direction_y: f32, curvature: f32, smoothness: f32, shadow: vec4<f32> }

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
fn g_ease(t_in: f32) -> f32 {
    var t: f32 = t_in;
    return 0.5 * (t + t * t * (3.0 - 2.0 * t));
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var dir: vec2<f32> = select(vec2<f32>(0.0, 1.0), normalize(vec2<f32>(params.direction_x, params.direction_y)), length(vec2<f32>(params.direction_x, params.direction_y)) > 0.0);
    var p: vec2<f32> = (uv - 0.5) * vec2<f32>(g_ratio(), 1.0);
    var e: f32 = 0.5 * (abs(dir.x) * g_ratio() + abs(dir.y));
    var w: f32 = 0.5 * (abs(dir.y) * g_ratio() + abs(dir.x));
    var across: vec2<f32> = vec2<f32>(-dir.y, dir.x);
    var d: f32 = dot(p, dir);
    var x: f32 = clamp(dot(p, across) / w, -1.0, 1.0);
    var s: f32 = max(params.smoothness, 0.001);
    var k: f32 = clamp(params.curvature, 0.0, 1.0) * min(1.0, w / e) * (1.0 - x * x);
    var t: f32 = frame.progress + k * frame.progress * (1.0 - frame.progress);
    var travel: f32 = 2.0 * (e + s);
    var edge: f32 = -e - s + travel * g_ease(t);
    var side: f32 = -e - s + travel * g_ease(frame.progress);
    var m: f32 = 1.0 - smoothstep(-s, s, d - edge);
    var lift: f32 = edge - side;
    var spread: f32 = 0.012 + 0.25 * lift;
    var to: vec4<f32> = g_to(uv);
    var caster: vec2<f32> = clamp((p + (edge - d) * dir) / vec2<f32>(g_ratio(), 1.0) + 0.5, vec2<f32>(0.0), vec2<f32>(1.0));
    var sh: f32 = params.shadow.w * sin(g_PI * frame.progress) * exp(-max(edge - d, 0.0) / spread) * m * g_from(caster).w * to.w;
    let sw_1 = mix(to.xyz, params.shadow.xyz, sh);
    to.x = sw_1.x;
    to.y = sw_1.y;
    to.z = sw_1.z;
    return mix(g_from(uv), to, m);
}
