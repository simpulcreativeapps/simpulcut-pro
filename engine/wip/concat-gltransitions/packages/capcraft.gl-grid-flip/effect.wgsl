// Grid Flip: ported from gl-transitions `GridFlip.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: TimDonselaar. Licence: MIT; see THIRD_PARTY_NOTICES.
// The image splits into a grid of cards that lift apart and turn over in perspective one after another, each one showing its part of the incoming image on its back
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { size_x: f32, size_y: f32, pause: f32, divider_width: f32, bgcolor: vec4<f32>, randomness: f32 }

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
const g_EDGE: f32 = 0.0012;
const g_EYE: f32 = 2.2;
const g_STAGGER: f32 = 0.55;
const g_LIGHT: vec2<f32> = vec2<f32>(-0.45, 0.3);
fn g_hash12(v_in: vec2<f32>) -> f32 {
    var v: vec2<f32> = v_in;
    var v3: vec3<f32> = fract(vec3<f32>(v.xyx) * 0.1031);
    v3 += dot(v3, v3.yzx + 33.33);
    return fract((v3.x + v3.y) * v3.z);
}

fn g_easeInOut(t_in: f32) -> f32 {
    var t: f32 = t_in;
    return mix(t, t * t * (3.0 - 2.0 * t), 0.7);
}

fn g_pausePart() -> f32 {
    return clamp(params.pause, 0.05, 0.4);
}

fn g_flipTime(cell_in: vec2<f32>, grid_in: vec2<f32>, q_in: f32, stagger_in: f32) -> f32 {
    var cell: vec2<f32> = cell_in;
    var grid: vec2<f32> = grid_in;
    var q: f32 = q_in;
    var stagger: f32 = stagger_in;
    var wave: f32 = (cell.x + (grid.y - 1.0 - cell.y)) / max(grid.x + grid.y - 2.0, 1.0);
    var order: f32 = mix(wave, g_hash12(cell + 7.31), clamp(params.randomness, 0.0, 1.0));
    return g_easeInOut(clamp((q - order * stagger) / (1.0 - stagger), 0.0, 1.0));
}

fn g_gapAmount() -> f32 {
    var pp: f32 = g_pausePart();
    return smoothstep(0.0, pp, frame.progress) * (1.0 - smoothstep(1.0 - pp, 1.0, frame.progress));
}

fn g_aa(d_in: f32, e_in: f32) -> f32 {
    var d: f32 = d_in;
    var e: f32 = e_in;
    return clamp(d / max(2.0 * e, 1e-6) + 0.5, 0.0, 1.0);
}

fn g_boxShadow(p_in: vec2<f32>, halfSize_in: vec2<f32>, blur_in: f32) -> f32 {
    var p: vec2<f32> = p_in;
    var halfSize: vec2<f32> = halfSize_in;
    var blur: f32 = blur_in;
    var d: vec2<f32> = abs(p) - halfSize;
    var dist: f32 = length(max(d, vec2<f32>(0.0))) + min(max(d.x, d.y), 0.0);
    return 1.0 - smoothstep(-blur, blur, dist);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var grid: vec2<f32> = max(vec2<f32>(vec2<i32>(i32(params.size_x), i32(params.size_y))), vec2<f32>(1.0));
    var frame_: vec2<f32> = vec2<f32>(g_ratio(), 1.0);
    var tileSize: vec2<f32> = frame_ / grid;
    var cell: vec2<f32> = clamp(floor(uv * grid), vec2<f32>(0.0), grid - 1.0);
    var pos: vec2<f32> = uv * frame_;
    var gapOpen: f32 = g_gapAmount();
    var minSide: f32 = min(tileSize.x, tileSize.y);
    var gap: f32 = clamp(params.divider_width, 0.0, 0.4) * minSide * gapOpen;
    var halfTile: vec2<f32> = 0.5 * tileSize - gap;
    var eye: f32 = g_EYE * max(tileSize.x, tileSize.y);
    var pp: f32 = 0.6 * g_pausePart();
    var q: f32 = clamp((frame.progress - pp) / (1.0 - 2.0 * pp), 0.0, 1.0);
    var stagger: f32 = select(0.0, g_STAGGER, grid.x * grid.y > 1.5);
    var c1: vec4<f32> = vec4<f32>(0.0);
    var c2: vec4<f32> = vec4<f32>(0.0);
    var m1: f32 = 0.0;
    var m2: f32 = 0.0;
    var z1: f32 = 1e9;
    var z2: f32 = 1e9;
    var rest1: bool = true;
    var rest2: bool = true;
    var shadowBg: f32 = 0.0;
    var shadowFlip: f32 = 0.0;
    for (var j: i32 = -1; j <= 1; j++) {
        for (var i: i32 = -1; i <= 1; i++) {
            var nc: vec2<f32> = cell + vec2<f32>(f32(i), f32(j));
            if (nc.x < 0.0 || nc.y < 0.0 || nc.x > grid.x - 1.0 || nc.y > grid.y - 1.0) {
                continue;
            }
            var t: f32 = g_flipTime(nc, grid, q, stagger);
            var a: f32 = g_PI * t;
            var ca: f32 = cos(a);
            var sa: f32 = sin(a);
            var rest: bool = t <= 0.0 || t >= 1.0;
            if (rest) {
                ca = select(-1.0, 1.0, t <= 0.0);
                sa = 0.0;
            }
            var center: vec2<f32> = (nc + 0.5) * tileSize;
            var q: vec2<f32> = pos - center;
            var lift: f32 = 0.05 * gapOpen * minSide + 0.35 * halfTile.x * sa;
            var shOffset: vec2<f32> = -g_LIGHT * lift;
            var shHalf: vec2<f32> = vec2<f32>(halfTile.x * abs(ca) + 0.5 * lift, halfTile.y);
            var sh: f32 = g_boxShadow(q - shOffset, shHalf, 0.01 * minSide + 0.5 * lift);
            shadowBg = 1.0 - (1.0 - shadowBg) * (1.0 - 0.45 * gapOpen * sh);
            shadowFlip = max(shadowFlip, 0.45 * sa * sa * sh);
            var den: f32 = eye * ca - q.x * sa;
            if (abs(den) < 1e-6) {
                continue;
            }
            var s: f32 = eye * ca / den;
            if (s <= 0.0) {
                continue;
            }
            var hit: vec3<f32> = vec3<f32>(s * q.x, s * q.y, eye * (1.0 - s));
            var u: f32 = hit.x * ca - hit.z * sa;
            var xa: f32 = halfTile.x * ca * eye / (eye + halfTile.x * sa);
            var xb: f32 = -halfTile.x * ca * eye / (eye - halfTile.x * sa);
            var dx: f32 = min(q.x - min(xa, xb), max(xa, xb) - q.x);
            var dy: f32 = (halfTile.y - abs(hit.y)) / s;
            var e: f32 = max(min(g_EDGE, gap), g_EDGE * min(8.0 * sa, 1.0));
            var m: f32 = g_aa(min(dx, dy), e);
            if (m <= 0.0) {
                continue;
            }
            var front: bool = ca > 0.0;
            var src: vec2<f32> = (center + vec2<f32>(select(-u, u, front), hit.y)) / frame_;
            var col: vec4<f32> = select(g_to(src), g_from(src), front);
            if (!rest) {
                var nx: f32 = select(-sa, sa, front);
                var lit: f32 = abs(ca) + nx * g_LIGHT.x;
                let sw_1 = col.xyz * (mix(0.35, 1.0, clamp(lit, 0.0, 1.0)) + 0.25 * max(lit - 1.0, 0.0));
                col.x = sw_1.x;
                col.y = sw_1.y;
                col.z = sw_1.z;
                let sw_2 = col.xyz + (0.12 * sa * (1.0 - smoothstep(0.0, 3.0 * g_EDGE, min(dx, dy))));
                col.x = sw_2.x;
                col.y = sw_2.y;
                col.z = sw_2.z;
            }
            if (s < z1) {
                c2 = c1;
                m2 = m1;
                z2 = z1;
                rest2 = rest1;
                c1 = col;
                m1 = m;
                z1 = s;
                rest1 = rest;
            } else if (s < z2) {
                c2 = col;
                m2 = m;
                z2 = s;
                rest2 = rest;
            }
        }
    }
    var color: vec4<f32> = params.bgcolor;
    let sw_3 = color.xyz * (1.0 - clamp(max(shadowBg, shadowFlip), 0.0, 1.0));
    color.x = sw_3.x;
    color.y = sw_3.y;
    color.z = sw_3.z;
    if (rest2) {
        let sw_4 = c2.xyz * (1.0 - shadowFlip);
        c2.x = sw_4.x;
        c2.y = sw_4.y;
        c2.z = sw_4.z;
    }
    if (rest1) {
        let sw_5 = c1.xyz * (1.0 - shadowFlip);
        c1.x = sw_5.x;
        c1.y = sw_5.y;
        c1.z = sw_5.z;
    }
    color = mix(color, c2, m2);
    color = mix(color, c1, m1);
    return color;
}
