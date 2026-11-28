// Shockwave: ported from gl-transitions `Shockwave.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: Gilad Levi, github @Giladx. Licence: MIT; see THIRD_PARTY_NOTICES.
// A diagonal shockwave breaks the outgoing image into tiny falling glass tiles. Each tile slips away with a brief chromatic split and neon edge glow, revealing the incoming image beneath it.
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { tile_size: f32, scatter: f32, diagonal: f32, prism: f32, glow: f32 }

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


fn g_toseeHash(p_in: vec2<f32>) -> f32 {
    var p: vec2<f32> = p_in;
    return fract(sin(dot(p, vec2<f32>(127.1, 311.7))) * 43758.5453123);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var size: f32 = max(params.tile_size, 0.008);
    var grid: vec2<f32> = max(vec2<f32>(1.0), floor(vec2<f32>(g_ratio(), 1.0) / size));
    var cell: vec2<f32> = floor(uv * grid);
    var cellUV: vec2<f32> = fract(uv * grid);
    var centerUV: vec2<f32> = (cell + 0.5) / grid;
    var sweep: f32 = mix(centerUV.x, 0.64 * centerUV.x + 0.36 * (1.0 - centerUV.y), clamp(params.diagonal, 0.0, 1.0));
    var noise: f32 = g_toseeHash(cell);
    var start: f32 = 0.62 * sweep + 0.07 * noise;
    var t: f32 = clamp((frame.progress - start) / 0.29, 0.0, 1.0);
    var movement: f32 = t * clamp(params.scatter, 0.0, 1.5);
    var wobble: f32 = g_toseeHash(cell + vec2<f32>(19.3, 7.7)) * 2.0 - 1.0;
    var drift: vec2<f32> = vec2<f32>(0.65 * wobble, -0.95) * movement;
    var movingCellUV: vec2<f32> = cellUV - drift;
    var inside: f32 = step(0.012, movingCellUV.x) * step(movingCellUV.x, 0.988) * step(0.012, movingCellUV.y) * step(movingCellUV.y, 0.988);
    var tileShape: f32 = mix(1.0, inside, smoothstep(0.0, 0.13, t));
    var oldVisibility: f32 = 1.0 - smoothstep(0.48, 0.87, t);
    var oldMask: f32 = tileShape * oldVisibility;
    var oldUV: vec2<f32> = clamp(uv - drift / grid, vec2<f32>(0.0), vec2<f32>(1.0));
    var oldColor: vec4<f32> = g_from(oldUV);
    var flare: f32 = sin(3.14159265 * t);
    var shift: vec2<f32> = vec2<f32>(0.006, -0.002) * params.prism * flare;
    var offsetColor: vec4<f32> = g_from(clamp(oldUV + shift, vec2<f32>(0.0), vec2<f32>(1.0)));
    oldColor.x = offsetColor.x;
    var result: vec4<f32> = mix(g_to(uv), oldColor, oldMask);
    var edgeDistance: f32 = min(min(movingCellUV.x, 1.0 - movingCellUV.x), min(movingCellUV.y, 1.0 - movingCellUV.y));
    var edge: f32 = (1.0 - smoothstep(0.0, 0.10, edgeDistance)) * inside;
    var cyan: vec3<f32> = vec3<f32>(0.12, 0.95, 1.0);
    var pink: vec3<f32> = vec3<f32>(1.0, 0.20, 0.65);
    var rimColor: vec3<f32> = mix(cyan, pink, g_toseeHash(cell + vec2<f32>(5.4, 28.6)));
    let sw_1 = clamp(result.xyz + rimColor * edge * flare * params.glow * oldMask * 0.60, vec3<f32>(0.0), vec3<f32>(1.0));
    result.x = sw_1.x;
    result.y = sw_1.y;
    result.z = sw_1.z;
    return result;
}
