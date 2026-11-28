// Bloom: ported from gl-transitions `BloomDissolve.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// The highlights of the outgoing image blow out into a soft, wide glow that floods the frame; under it the incoming image takes over, then the glow subsides back into its highlights while the image stays sharp
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { spread: f32, threshold: f32, power: f32, tint: vec4<f32> }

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


const g_PAIRS: i32 = 10;
const g_GOLDEN_ANGLE: f32 = 2.399963;
fn g_hash12(v_in: vec2<f32>) -> f32 {
    var v: vec2<f32> = v_in;
    var v3: vec3<f32> = fract(vec3<f32>(v.xyx) * 0.1031);
    v3 += dot(v3, v3.yzx + 33.33);
    return fract((v3.x + v3.y) * v3.z);
}

fn g_mirror(v_in: vec2<f32>) -> vec2<f32> {
    var v: vec2<f32> = v_in;
    return 1.0 - abs(1.0 - ((v) - (2.0) * floor((v) / (2.0))));
}

fn g_image(st_in: vec2<f32>, m_in: f32) -> vec4<f32> {
    var st: vec2<f32> = st_in;
    var m: f32 = m_in;
    if (m <= 0.0) {
        var c: vec4<f32> = g_from(st);
        return vec4<f32>(c.xyz * c.w, c.w);
    }
    if (m >= 1.0) {
        var c: vec4<f32> = g_to(st);
        return vec4<f32>(c.xyz * c.w, c.w);
    }
    var a: vec4<f32> = g_from(st);
    var b: vec4<f32> = g_to(st);
    return mix(vec4<f32>(a.xyz * a.w, a.w), vec4<f32>(b.xyz * b.w, b.w), m);
}

fn g_glow(c_in: vec4<f32>, knee_in: f32) -> vec3<f32> {
    var c: vec4<f32> = c_in;
    var knee: f32 = knee_in;
    var lum: f32 = dot(c.xyz, vec3<f32>(0.2126, 0.7152, 0.0722));
    return c.xyz * smoothstep(knee, knee + max(0.3 * (1.0 - knee), 1e-3), lum);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var p: f32 = frame.progress;
    var amount: f32 = 4.0 * p * (1.0 - p);
    var peak: f32 = amount * amount;
    var flood: f32 = peak * peak * peak;
    var m: f32 = smoothstep(0.44, 0.56, p);
    if (amount <= 0.0) {
        return select(g_to(uv), g_from(uv), m < 0.5);
    }
    var c: vec4<f32> = g_image(uv, m);
    if (c.w <= 0.0) {
        return vec4<f32>(0.0);
    }
    let sw_1 = c.xyz / (c.w);
    c.x = sw_1.x;
    c.y = sw_1.y;
    c.z = sw_1.z;
    var knee: f32 = params.threshold * (1.0 - 0.3 * peak) * (1.0 - flood);
    var radius: f32 = params.spread * amount;
    var cell: vec2<f32> = floor(uv * vec2<f32>(g_ratio(), 1.0) * 997.0);
    var spin: f32 = 6.2831853 * g_hash12(cell);
    var shift: f32 = g_hash12(cell + 71.0);
    var bloom: vec3<f32> = vec3<f32>(0.0);
    var soft: vec4<f32> = vec4<f32>(0.0);
    var total: f32 = 0.0;
    for (var i: i32 = 0; i < g_PAIRS; i++) {
        var s: f32 = (f32(i) + shift) / f32(g_PAIRS);
        var r: f32 = s * s;
        var a: f32 = f32(i) * g_GOLDEN_ANGLE + spin;
        var offset: vec2<f32> = radius * r * vec2<f32>(cos(a) / g_ratio(), sin(a));
        var i0: vec4<f32> = g_image(g_mirror(uv + offset), m);
        var i1: vec4<f32> = g_image(g_mirror(uv - offset), m);
        var l: vec3<f32> = g_glow(i0, knee) + g_glow(i1, knee);
        var w: f32 = 1.0 - 0.75 * s;
        bloom += w * mix(vec3<f32>(1.0), params.tint.xyz, smoothstep(0.0, 0.5, r)) * l;
        total += w;
        var sw: f32 = (1.0 - s) * (1.0 - s);
        soft += sw * (i0 + i1);
    }
    bloom /= 2.0 * total;
    var blurred: vec3<f32> = select(c.xyz, soft.xyz / soft.w, soft.w > 0.0);
    var base: vec3<f32> = mix(c.xyz, blurred, 0.7 * flood);
    bloom *= params.power * peak * (1.0 + 2.0 * flood);
    bloom = 0.92 * (1.0 - exp(-bloom));
    base = min(base * (1.0 + 0.25 * peak), vec3<f32>(1.0));
    return vec4<f32>(base + bloom - base * bloom, c.w);
}
