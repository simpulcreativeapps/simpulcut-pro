// Bullseyes: ported from gl-transitions `Bullseyes.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// The outgoing image turns into a patchwork of small and large squares where concentric circles, squares and diamonds in flat colors of both images keep pulsing outwards, one inside another, from the middle of the frame to its corners; the last pulse of each square opens onto the incoming image
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { count: f32, split: f32, spread: f32 }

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


fn g_hash12(v_in: vec2<f32>) -> f32 {
    var v: vec2<f32> = v_in;
    var v3: vec3<f32> = fract(vec3<f32>(v.xyx) * 0.1031);
    v3 += dot(v3, v3.yzx + 33.33);
    return fract((v3.x + v3.y) * v3.z);
}

fn g_metric(q_in: vec2<f32>, kind_in: f32) -> f32 {
    var q: vec2<f32> = q_in;
    var kind: f32 = kind_in;
    q = abs(q);
    if (kind < 0.45) {
        return length(q) / 1.4143;
    }
    if (kind < 0.75) {
        return max(q.x, q.y);
    }
    return 0.5 * (q.x + q.y);
}

fn g_premultiplied(c_in: vec4<f32>) -> vec4<f32> {
    var c: vec4<f32> = c_in;
    return vec4<f32>(c.xyz * c.w, c.w);
}

fn g_flatColor(c_in: vec2<f32>, e_in: vec2<f32>, incoming_in: bool) -> vec4<f32> {
    var c: vec2<f32> = c_in;
    var e: vec2<f32> = e_in;
    var incoming: bool = incoming_in;
    var s: vec4<f32> = vec4<f32>(0.0);
    for (var i: i32 = 0; i < 4; i++) {
        var st: vec2<f32> = c + e * vec2<f32>(select(1.0, -1.0, i < 2), select(-1.0, 1.0, i == 1 || i == 3));
        s += 0.25 * g_premultiplied(select(g_from(st), g_to(st), incoming));
    }
    return s;
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var n: f32 = max(floor(params.count + 0.5), 1.0);
    var res: vec2<f32> = floor(n * vec2<f32>(max(g_ratio(), 1.0), max(1.0 / g_ratio(), 1.0)) + 0.5);
    var g: vec2<f32> = uv * res;
    var cell: vec2<f32> = floor(g);
    var salt: f32 = 1.0;
    if (g_hash12(cell + 3.0) < params.split) {
        salt = 2.0;
        res *= 2.0;
        g = uv * res;
        cell = floor(g);
    }
    var seed: f32 = g_hash12(cell + 7.0 * salt);
    var kind: f32 = g_hash12(cell + 31.0 * salt);
    var q: vec2<f32> = 2.0 * (g - cell) - 1.0;
    var c: vec2<f32> = (cell + 0.5) / res;
    var asp: vec2<f32> = vec2<f32>(g_ratio(), 1.0);
    var away: f32 = length((c - 0.5) * asp) / (0.5 * length(asp));
    var delay: f32 = 0.45 * params.spread * clamp(1.25 * mix(away, seed, 0.3) - 0.25, 0.0, 1.0);
    var life: f32 = 1.0 - 0.45 * params.spread;
    var d: f32 = g_metric(q, kind);
    var aa: f32 = 0.0028 * res.y * (select(1.0, 0.7071, kind < 0.45 || kind >= 0.75));
    var off: vec2<f32> = 0.3 / res;
    var col: vec4<f32> = g_premultiplied(g_from(uv));
    for (var i: i32 = 0; i < 5; i++) {
        var s: f32 = clamp(((frame.progress - delay) / life - 0.13 * f32(i)) / 0.48, 0.0, 1.0);
        s = select(s * (0.55 + 0.45 * s * s), s * (1.6 - 0.6 * s), i < 4);
        var r: f32 = s * (1.0 + 2.0 * aa) - aa;
        var m: f32 = 1.0 - smoothstep(r - aa, r + aa, d);
        if (i == 4) {
            m = max(m, smoothstep(0.7, 0.96, s));
        }
        if (m > 0.0) {
            var l: vec4<f32>;
            if (i == 4) {
                l = g_premultiplied(g_to(uv));
            } else {
                var o: vec2<f32> = select(select(select(vec2<f32>(-1.0), vec2<f32>(-1.0, 1.0), i == 2), vec2<f32>(1.0), i == 1), vec2<f32>(0.0), i == 0);
                l = g_flatColor(c + off * o, 0.06 / res, i == 0 || i == 2);
            }
            col = mix(col, l, m);
        }
    }
    return select(vec4<f32>(0.0), vec4<f32>(col.xyz / col.w, col.w), col.w > 0.0);
}
