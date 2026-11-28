// Datamosh: ported from gl-transitions `StripDatamoshGlitch.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: bread. Licence: MIT; see THIRD_PARTY_NOTICES.
// A datamosh glitch: torn strips, chroma shifts and scan noise drag the outgoing image into the incoming one
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { strength: f32, horizontal_bars: f32, vertical_slits: f32, tear: f32, chroma: f32, residue: f32, noise_amount: f32, scan_amount: f32, flash_amount: f32 }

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
fn g_hash_float(n_in: f32) -> f32 {
    var n: f32 = n_in;
    return fract(sin(n) * 43758.5453123);
}

fn g_hash_vec2(p_in: vec2<f32>) -> f32 {
    var p: vec2<f32> = p_in;
    return fract(sin(dot(p, vec2<f32>(127.1, 311.7))) * 43758.5453123);
}

fn g_sat(v_in: f32) -> f32 {
    var v: f32 = v_in;
    return clamp(v, 0.0, 1.0);
}

fn g_burst() -> f32 {
    return pow(max(0.0, sin(frame.progress * g_PI)), 0.42) * params.strength;
}

fn g_safeUv(uv_in: vec2<f32>) -> vec2<f32> {
    var uv: vec2<f32> = uv_in;
    return clamp(uv, vec2<f32>(0.0), vec2<f32>(1.0));
}

fn g_stripeY(uv_in: vec2<f32>, density_in: f32, seed_in: f32, minWidth_in: f32, maxWidth_in: f32) -> f32 {
    var uv: vec2<f32> = uv_in;
    var density: f32 = density_in;
    var seed: f32 = seed_in;
    var minWidth: f32 = minWidth_in;
    var maxWidth: f32 = maxWidth_in;
    var y: f32 = uv.y * density + seed * 0.137;
    var id: f32 = floor(y);
    var f: f32 = fract(y);
    var c: f32 = g_hash_vec2(vec2<f32>(id, seed));
    var w: f32 = mix(minWidth, maxWidth, g_hash_vec2(vec2<f32>(id + 9.17, seed + 2.31)));
    return 1.0 - smoothstep(w, w + 0.018, abs(f - c));
}

fn g_stripeX(uv_in: vec2<f32>, density_in: f32, seed_in: f32, minWidth_in: f32, maxWidth_in: f32) -> f32 {
    var uv: vec2<f32> = uv_in;
    var density: f32 = density_in;
    var seed: f32 = seed_in;
    var minWidth: f32 = minWidth_in;
    var maxWidth: f32 = maxWidth_in;
    var x: f32 = uv.x * density + seed * 0.091;
    var id: f32 = floor(x);
    var f: f32 = fract(x);
    var c: f32 = g_hash_vec2(vec2<f32>(id, seed + 41.0));
    var w: f32 = mix(minWidth, maxWidth, g_hash_vec2(vec2<f32>(id + 4.7, seed + 8.9)));
    return 1.0 - smoothstep(w, w + 0.012, abs(f - c));
}

fn g_brokenGate(uv_in: vec2<f32>, row_in: f32, rnd_in: f32, frame__in: f32) -> f32 {
    var uv: vec2<f32> = uv_in;
    var row: f32 = row_in;
    var rnd: f32 = rnd_in;
    var frame_: f32 = frame__in;
    var segs: f32 = mix(1.0, 9.0, g_hash_vec2(vec2<f32>(row, frame_ + 44.0)));
    var seg: f32 = floor(uv.x * segs);
    return step(0.16, g_hash_vec2(vec2<f32>(seg, row + frame_ * 3.0 + rnd)));
}

fn g_horizontalMask(uv_in: vec2<f32>, frame__in: f32) -> f32 {
    var uv: vec2<f32> = uv_in;
    var frame_: f32 = frame__in;
    var r1: f32 = floor((uv.y + g_hash_float(frame_) * 0.031) * params.horizontal_bars * 0.38);
    var r2: f32 = floor((uv.y + g_hash_float(frame_ + 2.0) * 0.013) * params.horizontal_bars);
    var r3: f32 = floor((uv.y + g_hash_float(frame_ + 7.0) * 0.006) * params.horizontal_bars * 3.4);
    var thick: f32 = g_stripeY(uv, params.horizontal_bars * 0.38, frame_ + 1.0, 0.035, 0.22);
    var mid: f32 = g_stripeY(uv, params.horizontal_bars, frame_ + 4.0, 0.014, 0.11);
    var hair: f32 = g_stripeY(uv, params.horizontal_bars * 3.4, frame_ + 9.0, 0.004, 0.035);
    thick *= step(0.42, g_hash_vec2(vec2<f32>(r1, frame_ + 10.0)));
    mid *= step(0.48, g_hash_vec2(vec2<f32>(r2, frame_ + 20.0)));
    hair *= step(0.62, g_hash_vec2(vec2<f32>(r3, frame_ + 30.0)));
    thick *= g_brokenGate(uv, r1, g_hash_vec2(vec2<f32>(r1, frame_)), frame_);
    mid *= g_brokenGate(uv, r2, g_hash_vec2(vec2<f32>(r2, frame_)), frame_ + 3.0);
    return g_sat(max(thick, max(mid, hair)));
}

fn g_verticalMask(uv_in: vec2<f32>, frame__in: f32) -> f32 {
    var uv: vec2<f32> = uv_in;
    var frame_: f32 = frame__in;
    var col: f32 = floor((uv.x + g_hash_float(frame_ + 12.0) * 0.017) * params.vertical_slits);
    var slit: f32 = g_stripeX(uv, params.vertical_slits, frame_ + 13.0, 0.01, 0.075);
    slit *= step(0.66, g_hash_vec2(vec2<f32>(col, frame_ + 19.0)));
    return g_sat(slit);
}

fn g_chromaFrom(uv_in: vec2<f32>, s_in: vec2<f32>) -> vec4<f32> {
    var uv: vec2<f32> = uv_in;
    var s: vec2<f32> = s_in;
    uv = g_safeUv(uv);
    var center: vec4<f32> = g_from(uv);
    return vec4<f32>(g_from(g_safeUv(uv + s)).x, center.y, g_from(g_safeUv(uv - s)).z, center.w);
}

fn g_chromaTo(uv_in: vec2<f32>, s_in: vec2<f32>) -> vec4<f32> {
    var uv: vec2<f32> = uv_in;
    var s: vec2<f32> = s_in;
    uv = g_safeUv(uv);
    var center: vec4<f32> = g_to(uv);
    return vec4<f32>(g_to(g_safeUv(uv - s)).x, center.y, g_to(g_safeUv(uv + s)).z, center.w);
}

fn g_distortUv(uv_in: vec2<f32>, dir_in: f32, b_in: f32, h_in: f32, v_in: f32, frame__in: f32) -> vec2<f32> {
    var uv: vec2<f32> = uv_in;
    var dir: f32 = dir_in;
    var b: f32 = b_in;
    var h: f32 = h_in;
    var v: f32 = v_in;
    var frame_: f32 = frame__in;
    var row: f32 = floor(uv.y * params.horizontal_bars);
    var col: f32 = floor(uv.x * params.vertical_slits);
    var rowRnd: f32 = g_hash_vec2(vec2<f32>(row, frame_));
    var colRnd: f32 = g_hash_vec2(vec2<f32>(col, frame_ + 27.0));
    var xTear: f32 = (rowRnd - 0.5) * 2.0 * params.tear * b * h;
    xTear += sin(uv.y * 120.0 + frame.progress * 95.0) * 0.006 * b;
    var yDrag: f32 = (colRnd - 0.5) * 0.13 * b * v;
    var micro: f32 = (g_hash_vec2(vec2<f32>(row, col + frame_)) - 0.5) * 0.018 * b * max(h, v);
    return uv + vec2<f32>(xTear * dir + micro, yDrag);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var b: f32 = g_burst();
    var frame_: f32 = floor(frame.progress * 30.0);
    var h: f32 = g_horizontalMask(uv, frame_);
    var v: f32 = g_verticalMask(uv, frame_);
    var glitch: f32 = g_sat(max(h, v * 0.75));
    var row: f32 = floor(uv.y * params.horizontal_bars);
    var rowRnd: f32 = g_hash_vec2(vec2<f32>(row, frame_ + 5.0));
    var bandDelay: f32 = (rowRnd - 0.5) * 0.30 * h;
    var reveal: f32 = smoothstep(0.18, 0.84, frame.progress + bandDelay);
    var split: vec2<f32> = vec2<f32>(params.chroma * b * (1.0 + 1.7 * glitch), params.chroma * 0.22 * b * v);
    var fromUv: vec2<f32> = g_distortUv(uv, 1.0, b, h, v, frame_);
    var toUv: vec2<f32> = g_distortUv(uv, -1.0, b, h, v, frame_);
    var color: vec4<f32> = mix(g_chromaFrom(fromUv, split), g_chromaTo(toUv, split), reveal);
    var smearUv: vec2<f32> = uv;
    smearUv.x += (rowRnd - 0.5) * 0.46 * b * h;
    smearUv.y += (g_hash_vec2(vec2<f32>(row, frame_ + 31.0)) - 0.5) * 0.045 * b * h;
    var sliceReveal: f32 = smoothstep(0.28, 0.78, frame.progress + (rowRnd - 0.5) * 0.22);
    var sliceColor: vec4<f32> = mix(g_chromaFrom(smearUv, split * 1.65), g_chromaTo(smearUv - vec2<f32>((rowRnd - 0.5) * 0.18 * b, 0.0), split * 1.65), sliceReveal);
    color = mix(color, sliceColor, h * b * params.residue);
    var hairLine: f32 = g_stripeY(uv, 190.0, frame_ + 55.0, 0.002, 0.012);
    hairLine *= step(0.70, g_hash_vec2(vec2<f32>(floor(uv.y * 190.0), frame_ + 56.0)));
    let sw_1 = color.xyz + (vec3<f32>(0.72, 0.90, 1.0) * hairLine * b * 0.28);
    color.x = sw_1.x;
    color.y = sw_1.y;
    color.z = sw_1.z;
    var scan: f32 = 0.5 + 0.5 * sin(uv.y * 980.0 + frame.progress * 130.0);
    let sw_2 = color.xyz * (1.0 - params.scan_amount * b * scan);
    color.x = sw_2.x;
    color.y = sw_2.y;
    color.z = sw_2.z;
    var nCell: vec2<f32> = floor(uv * vec2<f32>(360.0 * g_ratio(), 210.0));
    var n: f32 = g_hash_vec2(nCell + vec2<f32>(frame_ * 7.0, frame_ * 13.0));
    let sw_3 = color.xyz + ((n - 0.5) * params.noise_amount * b * (0.55 + glitch));
    color.x = sw_3.x;
    color.y = sw_3.y;
    color.z = sw_3.z;
    var luma: f32 = dot(color.xyz, vec3<f32>(0.299, 0.587, 0.114));
    let sw_4 = mix(color.xyz, vec3<f32>(luma), 0.18 * b * glitch);
    color.x = sw_4.x;
    color.y = sw_4.y;
    color.z = sw_4.z;
    var strobe: f32 = step(0.78, g_hash_vec2(vec2<f32>(frame_, 3.14))) * pow(b, 1.65);
    let sw_5 = color.xyz + (vec3<f32>(strobe * params.flash_amount));
    color.x = sw_5.x;
    color.y = sw_5.y;
    color.z = sw_5.z;
    return vec4<f32>(clamp(color.xyz, vec3<f32>(0.0), vec3<f32>(1.0)), color.w);
}
