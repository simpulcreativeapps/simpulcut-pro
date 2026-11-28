// Card Swipe: ported from gl-transitions `CardSwipe.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// The outgoing image is flicked off like the top card of a stack, swinging around a point below it as it flies out, while the incoming card behind it grows to fill the frame
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { direction_x: f32, direction_y: f32, rotation: f32, depth: f32, back_color: vec4<f32> }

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


const g_RADIUS: f32 = 0.045;
const g_AA: f32 = 0.002;
fn g_roundedBox(q_in: vec2<f32>, b_in: vec2<f32>, r_in: f32) -> f32 {
    var q: vec2<f32> = q_in;
    var b: vec2<f32> = b_in;
    var r: f32 = r_in;
    var d: vec2<f32> = abs(q) - b + r;
    return length(max(d, vec2<f32>(0.0))) + min(max(d.x, d.y), 0.0) - r;
}

fn g_premultiply(c_in: vec4<f32>) -> vec4<f32> {
    var c: vec4<f32> = c_in;
    return vec4<f32>(c.xyz * c.w, c.w);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var dl: f32 = length(vec2<f32>(params.direction_x, params.direction_y));
    var d: vec2<f32> = select(vec2<f32>(0.970143, 0.242536), vec2<f32>(params.direction_x, params.direction_y) / dl, dl > 1e-6);
    var q: vec2<f32> = (uv - 0.5) * vec2<f32>(g_ratio(), 1.0);
    var b: vec2<f32> = vec2<f32>(0.5 * g_ratio(), 0.5);
    var p: f32 = frame.progress;
    var h: f32 = clamp((p - 0.2) / 0.8, 0.0, 1.0);
    var g: f32 = h * h * (3.0 - 2.0 * h);
    var k: f32 = 1.0 - g;
    var sc: f32 = 1.0 - params.depth * k;
    var rb: f32 = g_RADIUS * min(1.0, 12.0 * k);
    var db: f32 = g_roundedBox(q, b * sc, rb);
    var cb: f32 = clamp(0.5 - db / max(g_AA * min(1.0, 40.0 * k), 1e-6), 0.0, 1.0);
    var tc: vec4<f32> = g_to(clamp(0.5 + (uv - 0.5) / sc, vec2<f32>(0.0), vec2<f32>(1.0)));
    let sw_1 = tc.xyz * (1.0 - 0.35 * k * k);
    tc.x = sw_1.x;
    tc.y = sw_1.y;
    tc.z = sw_1.z;
    var col: vec4<f32> = mix(g_premultiply(params.back_color), g_premultiply(tc), cb);
    var t: f32 = clamp(p / 0.75, 0.0, 1.0);
    var lift: f32 = smoothstep(0.0, 0.15, p);
    var u: f32 = min(t / 0.7, 1.0);
    var swing: f32 = u * u * (3.0 - 2.0 * u);
    var a: f32 = (select(-1.3, 1.3, d.x < 0.0)) * params.rotation * swing;
    var pivot: vec2<f32> = vec2<f32>(0.0, -1.1);
    var ca: f32 = cos(a);
    var sa: f32 = sin(a);
    var swung: vec2<f32> = pivot + mat2x2<f32>(ca, sa, -sa, ca) * -pivot;
    var far: f32 = 2.0 * length(b) + length(swung) + 0.3;
    var shift: vec2<f32> = d * far * t * t * (0.4 + 0.6 * t);
    var unrotate: mat2x2<f32> = mat2x2<f32>(ca, -sa, sa, ca);
    var r: vec2<f32> = unrotate * (q - shift - pivot) + pivot;
    var rf: f32 = g_RADIUS * lift;
    var sh: f32 = 0.6 * lift * (1.0 - t);
    if (sh > 0.0) {
        var rs: vec2<f32> = unrotate * (q - (0.03 * d + vec2<f32>(0.0, -0.03)) * lift - shift - pivot) + pivot;
        var ds: f32 = g_roundedBox(rs, b, rf);
        let sw_2 = col.xyz * (1.0 - sh * (1.0 - smoothstep(-0.05, 0.08, ds)));
        col.x = sw_2.x;
        col.y = sw_2.y;
        col.z = sw_2.z;
    }
    var df: f32 = g_roundedBox(r, b, rf);
    var cf: f32 = clamp(0.5 - df / max(g_AA * min(1.0, 40.0 * lift), 1e-6), 0.0, 1.0);
    var fc: vec4<f32> = g_from(clamp(r / vec2<f32>(g_ratio(), 1.0) + 0.5, vec2<f32>(0.0), vec2<f32>(1.0)));
    col = mix(col, g_premultiply(fc), cf);
    return select(vec4<f32>(0.0), vec4<f32>(col.xyz / col.w, col.w), col.w > 0.0);
}
