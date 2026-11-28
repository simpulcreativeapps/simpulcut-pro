// Gooey: ported from gl-transitions `GooeyWipe.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: gre. Licence: MIT; see THIRD_PARTY_NOTICES.
// Soft, glossy blobs of liquid pop up over the outgoing image, swell and melt into each other, revealing the incoming image until they cover the whole frame
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { blobs: f32, smoothness: f32, highlight: vec4<f32>, shadow: vec4<f32> }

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


fn g_hash(p_in: vec2<f32>) -> f32 {
    var p: vec2<f32> = p_in;
    var p3: vec3<f32> = fract(vec3<f32>(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

fn g_fold(p_in: vec2<f32>) -> vec2<f32> {
    var p: vec2<f32> = p_in;
    return 1.0 - abs(1.0 - ((p) - (2.0) * floor((p) / (2.0))));
}

fn g_blob(cell_in: vec2<f32>, rStart_in: f32, rEnd_in: f32) -> vec3<f32> {
    var cell: vec2<f32> = cell_in;
    var rStart: f32 = rStart_in;
    var rEnd: f32 = rEnd_in;
    var c: vec2<f32> = cell + 0.5 + 0.7 * (vec2<f32>(g_hash(cell + 0.5), g_hash(cell + 41.3)) - 0.5);
    var t0: f32 = 0.02 + 0.43 * g_hash(cell + 17.9);
    var s: f32 = clamp((frame.progress - t0) / (1.0 - t0), 0.0, 1.0);
    var pop: f32 = clamp((frame.progress - t0) / 0.12, 0.0, 1.0);
    pop = 1.0 - (1.0 - pop) * (1.0 - pop) * (1.0 - pop);
    var r: f32 = mix(rStart, 0.18, pop) + (rEnd - 0.18) * s * sqrt(s);
    r += 0.05 * sin(pop * 9.0) * (1.0 - s) * pop;
    return vec3<f32>(r, c);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var n: f32 = max(1.0, floor(params.blobs + 0.5));
    var cellSize: f32 = max(g_ratio(), 1.0) / n;
    var q: vec2<f32> = vec2<f32>(uv.x * g_ratio(), uv.y) / cellSize;
    var base: vec2<f32> = floor(q);
    var k: f32 = 0.02 + 0.25 * params.smoothness;
    var w: f32 = 0.16;
    var rStart: f32 = -(0.03 + 4.0 * k);
    var rEnd: f32 = 0.85 * sqrt(2.0) + w + 0.05;
    var m: f32 = 1e3;
    var sum: f32 = 0.0;
    var grad: vec2<f32> = vec2<f32>(0.0);
    var rNear: f32 = 0.0;
    for (var j: i32 = -3; j <= 3; j++) {
        for (var i: i32 = -3; i <= 3; i++) {
            var b: vec3<f32> = g_blob(base + vec2<f32>(f32(i), f32(j)), rStart, rEnd);
            var dq: vec2<f32> = q - b.yz;
            var l: f32 = length(dq);
            var dist: f32 = l - b.x;
            var g: vec2<f32> = dq / max(l, 1e-4);
            if (dist < m) {
                var scale: f32 = exp((dist - m) / k);
                sum = sum * scale + 1.0;
                grad = grad * scale + g;
                m = dist;
                rNear = b.x;
            } else {
                var wt: f32 = exp((m - dist) / k);
                sum += wt;
                grad += wt * g;
            }
        }
    }
    var d: f32 = m - k * log(sum);
    grad /= sum;
    var aa: f32 = 0.012 * n / 5.0;
    var inside: f32 = 1.0 - smoothstep(-aa, aa, d);
    var h: f32 = clamp(-d / w, 0.0, 1.0);
    var settle: f32 = 1.0 - smoothstep(0.45, 0.85, frame.progress);
    var tilt: f32 = (1.0 - h) * (1.0 - h) * settle;
    var nrm: vec3<f32> = normalize(vec3<f32>(grad * tilt * 3.0, 1.0));
    var halfway: vec3<f32> = normalize(vec3<f32>(-0.35, 0.45, 1.0) + vec3<f32>(0.0, 0.0, 1.0));
    var spec: f32 = pow(max(dot(nrm, halfway), 0.0), 200.0) * settle;
    var shade: f32 = 1.0 - tilt * (0.25 + 0.3 * clamp(dot(grad, vec2<f32>(0.6, -0.8)) + 0.3, 0.0, 1.0));
    var to: vec4<f32> = g_to(g_fold(uv - grad * tilt * 0.01 * cellSize / vec2<f32>(g_ratio(), 1.0)));
    var t2: f32 = tilt * tilt;
    var gloss: f32 = 0.3 * t2 * t2;
    let sw_1 = mix(to.xyz * shade, params.highlight.xyz, clamp(spec + gloss, 0.0, 1.0) * params.highlight.w);
    to.x = sw_1.x;
    to.y = sw_1.y;
    to.z = sw_1.z;
    var from_: vec4<f32> = g_from(uv);
    var sh: f32 = params.shadow.w * (1.0 - smoothstep(0.0, 0.15, d + 0.03)) * smoothstep(0.0, 0.3, rNear);
    let sw_2 = mix(from_.xyz, params.shadow.xyz, sh);
    from_.x = sw_2.x;
    from_.y = sw_2.y;
    from_.z = sw_2.z;
    return mix(from_, to, inside);
}
