// Shutter: ported from gl-transitions `ShutterWipe.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// A camera's focal-plane shutter fires across the frame, seen through the camera's gate: thin metal blades fan down from a tight stack above it until they overlap over the whole frame, then keep running down and stack below it, uncovering the incoming image from the top
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { blades: f32, tilt: f32, gate: f32, color: vec4<f32> }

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


const g_STACK: f32 = 0.016;
const g_REST: f32 = 0.05;
fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var n: f32 = clamp(f32(i32(params.blades)), 3.0, 10.0);
    var h: f32 = 1.7 / n + 0.02;
    var pile: f32 = (n - 1.0) * g_STACK;
    var travel: f32 = 1.0 + 2.0 * g_REST + h + pile;
    var t: vec2<f32> = clamp((frame.progress - vec2<f32>(0.0, 0.3)) / 0.7, vec2<f32>(0.0), vec2<f32>(1.0));
    var pos: vec2<f32> = 1.0 + g_REST + vec2<f32>(0.0, pile) - travel * t * t * (3.0 - 2.0 * t);
    var vel: vec2<f32> = travel * 6.0 * t * (1.0 - t) / 0.7;
    var x: f32 = (uv.x - 0.5) * g_ratio();
    var col: vec4<f32> = select(g_to(uv), g_from(uv), frame.progress < 0.5);
    for (var i: i32 = 0; i < 10; i++) {
        var k: f32 = f32(i) / (n - 1.0);
        if (k < 1.0001) {
            var v: f32 = mix(vel.x, vel.y, k);
            var d: f32 = uv.y - mix(pos.x, pos.y, k) + params.tilt * 0.1 * v * x;
            var aa: f32 = 0.002 + 0.005 * v;
            var sh: f32 = (1.0 - smoothstep(0.0, 0.03 + 0.012 * v, -d)) * (1.0 - smoothstep(-aa, aa, d));
            let sw_1 = col.xyz * (1.0 - 0.65 * params.color.w * sh * sh);
            col.x = sw_1.x;
            col.y = sw_1.y;
            col.z = sw_1.z;
            var l: f32 = clamp(d / h, 0.0, 1.0);
            var lip: f32 = smoothstep(0.003, 0.007, d) * (1.0 - smoothstep(0.007, 0.014, d));
            var s: f32 = (uv.y - d - 0.55 + 0.3 * x) * 2.5;
            var sheen: f32 = 0.3 * exp(-s * s) * (1.0 - l) * (1.0 - l);
            var metal: vec3<f32> = params.color.xyz * (1.3 - 0.75 * l) + (0.25 * lip + sheen) * (0.6 + 0.4 * params.color.xyz) * params.color.w;
            metal *= 0.4 + 0.6 * smoothstep(0.0, 0.005, d);
            var cover: f32 = smoothstep(-aa, aa, d) * (1.0 - smoothstep(h - aa, h + aa, d));
            col = mix(col, vec4<f32>(clamp(metal, vec3<f32>(0.0), vec3<f32>(1.0)), params.color.w), cover);
        }
    }
    var g: f32 = params.gate * smoothstep(0.0, 0.12, frame.progress) * (1.0 - smoothstep(0.88, 1.0, frame.progress));
    var c: vec2<f32> = abs(uv - 0.5) * vec2<f32>(g_ratio(), 1.0) - vec2<f32>(0.5 * g_ratio(), 0.5) + 1.5 * g;
    var e: f32 = length(max(c, vec2<f32>(0.0))) + min(max(c.x, c.y), 0.0) - 0.5 * g;
    var on: f32 = smoothstep(0.0, 0.002, params.gate) * smoothstep(0.0, 0.04, frame.progress) * (1.0 - smoothstep(0.96, 1.0, frame.progress));
    let sw_2 = col.xyz * (1.0 - 0.5 * params.color.w * on * smoothstep(-0.4 * g - 0.001, 0.0, e));
    col.x = sw_2.x;
    col.y = sw_2.y;
    col.z = sw_2.z;
    var housing: vec3<f32> = min(params.color.xyz * (1.5 - smoothstep(0.0, 0.2 * g + 0.001, e)), vec3<f32>(1.0));
    return mix(col, vec4<f32>(housing, params.color.w), on * smoothstep(-0.002, 0.002, e));
}
