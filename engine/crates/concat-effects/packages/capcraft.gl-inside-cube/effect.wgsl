// Inside Cube: ported from gl-transitions `InsideCube.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// The camera stands inside a cube: the outgoing image covers the wall in front of it and the view turns toward the next inner wall, so the outgoing image swings away in perspective as the incoming one turns into view, the walls darkening into the shaded inner corner between them
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { direction_x: f32, direction_y: f32, fov: f32, shading: f32, background: vec4<f32> }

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
const g_EDGE: f32 = 0.002;
fn g_premultiply(c_in: vec4<f32>) -> vec4<f32> {
    var c: vec4<f32> = c_in;
    return vec4<f32>(c.xyz * c.w, c.w);
}

fn g_cornerShadow(dist_in: f32, size_in: f32) -> f32 {
    var dist: f32 = dist_in;
    var size: f32 = size_in;
    var k: f32 = 1.0 - smoothstep(0.0, size, dist);
    return k * k;
}

fn g_wallColor(l_in: vec2<f32>, incoming_in: bool, vertical_in: bool, s_in: f32) -> vec4<f32> {
    var l: vec2<f32> = l_in;
    var incoming: bool = incoming_in;
    var vertical: bool = vertical_in;
    var s: f32 = s_in;
    var h: vec2<f32> = vec2<f32>(l.x * s, l.y);
    var p: vec2<f32> = select(h, h.yx, vertical);
    var st: vec2<f32> = clamp(p / vec2<f32>(g_ratio(), 1.0) + 0.5, vec2<f32>(0.0), vec2<f32>(1.0));
    return g_premultiply(select(g_from(st), g_to(st), incoming));
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var vertical: bool = abs(vec2<f32>(params.direction_x, params.direction_y).y) > abs(vec2<f32>(params.direction_x, params.direction_y).x);
    var s: f32 = select(1.0, -1.0, (select(vec2<f32>(params.direction_x, params.direction_y).x, vec2<f32>(params.direction_x, params.direction_y).y, vertical)) < 0.0);
    var p: vec2<f32> = (uv - 0.5) * vec2<f32>(g_ratio(), 1.0);
    var q: vec2<f32> = select(p, p.yx, vertical);
    q.x *= s;
    var A: f32 = select(0.5 * g_ratio(), 0.5, vertical);
    var B: f32 = select(0.5, 0.5 * g_ratio(), vertical);
    var F: f32 = A / tan(radians(clamp(params.fov, 55.0, 170.0)) * 0.5);
    var e: f32 = smoothstep(0.0, 1.0, frame.progress);
    var th: f32 = 0.5 * g_PI * e;
    var c: f32 = cos(th);
    var sn: f32 = sin(th);
    var amount: f32 = max(sin(g_PI * e), 0.0);
    var aa: f32 = g_EDGE * min(1.0, 40.0 * amount) + 1e-6;
    var shadow: f32 = params.shading * min(1.0, 4.0 * amount);
    var cam: vec2<f32> = (A - F) * e * vec2<f32>(1.0, -1.0);
    var d: vec2<f32> = vec2<f32>(q.x * c + F * sn, F * c - q.x * sn);
    var P: vec2<f32> = vec2<f32>(A, F) - cam;
    var sc: f32 = F * (P.x * c - P.y * sn) / max(P.x * sn + P.y * c, 1e-6);
    var tf: f32 = select(1e6, (F - cam.y) / d.y, d.y > 1e-6);
    var af: f32 = cam.x + tf * d.x;
    var lf: vec2<f32> = vec2<f32>(af, q.y * tf);
    var ti: f32 = select(1e6, (A - cam.x) / d.x, d.x > 1e-6);
    var ai: f32 = (F - A) - (cam.y + ti * d.y);
    var li: vec2<f32> = vec2<f32>(ai, q.y * ti);
    var size: f32 = 0.8 * min(A, B);
    var edgeF: f32 = g_cornerShadow(A - af, size) + 0.5 * g_cornerShadow(B - abs(lf.y), size);
    var edgeI: f32 = g_cornerShadow(ai + A, size) + 0.5 * g_cornerShadow(B - abs(li.y), size);
    var shadeF: f32 = (1.0 - params.shading * 0.8 * (1.0 - c)) * (1.0 - 0.7 * shadow * min(edgeF, 1.0));
    var shadeI: f32 = (1.0 - params.shading * 0.8 * (1.0 - sn)) * (1.0 - 0.7 * shadow * min(edgeI, 1.0));
    var wF: f32 = clamp(0.5 + (sc - q.x) / aa, 0.0, 1.0);
    var covF: f32 = wF * clamp(0.5 + (B / tf - abs(q.y)) / aa, 0.0, 1.0) * clamp(0.5 + (af + A) * d.y / (tf * F * aa), 0.0, 1.0);
    var covI: f32 = (1.0 - wF) * clamp(0.5 + (B / ti - abs(q.y)) / aa, 0.0, 1.0) * clamp(0.5 + (A - ai) * d.x / (ti * F * aa), 0.0, 1.0);
    var colF: vec4<f32> = select(vec4<f32>(0.0), g_wallColor(lf, false, vertical, s), covF > 0.0);
    var colI: vec4<f32> = select(vec4<f32>(0.0), g_wallColor(li, true, vertical, s), covI > 0.0);
    let sw_1 = colF.xyz * (shadeF);
    colF.x = sw_1.x;
    colF.y = sw_1.y;
    colF.z = sw_1.z;
    let sw_2 = colI.xyz * (shadeI);
    colI.x = sw_2.x;
    colI.y = sw_2.y;
    colI.z = sw_2.z;
    var bg: vec4<f32> = g_premultiply(params.background);
    var cov: f32 = covF + covI;
    if (cov < 1.0) {
        var tb: f32 = min(B / max(abs(q.y), 1e-6), min(tf, ti));
        var fl: vec2<f32> = cam + tb * d;
        var edgeB: f32 = g_cornerShadow(F - fl.y, size) + g_cornerShadow(A - fl.x, size);
        let sw_3 = bg.xyz * (1.0 - 0.5 * shadow * min(edgeB, 1.0));
        bg.x = sw_3.x;
        bg.y = sw_3.y;
        bg.z = sw_3.z;
    }
    var col: vec4<f32> = colF * covF + colI * covI + bg * (1.0 - cov);
    return select(vec4<f32>(0.0), vec4<f32>(col.xyz / col.w, col.w), col.w > 0.0);
}
