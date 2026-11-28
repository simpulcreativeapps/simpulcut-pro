// Glitch Memories: ported from gl-transitions `GlitchMemories.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: Gunnar Roth. Licence: MIT; see THIRD_PARTY_NOTICES.
// A crossfade with glitchy, color-shifted blocks
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { unused: f32 }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}


fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var p: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var block: vec2<f32> = floor(p.xy / vec2<f32>(16));
    var uv_noise: vec2<f32> = block / vec2<f32>(64);
    uv_noise += floor(vec2<f32>(frame.progress) * vec2<f32>(1200.0, 3500.0)) / vec2<f32>(64);
    var dist: vec2<f32> = (fract(uv_noise) - 0.5) * 0.3 * (1.0 - frame.progress) * smoothstep(0.0, 0.05, frame.progress);
    var red: vec2<f32> = p + dist * 0.2;
    var green: vec2<f32> = p + dist * 0.3;
    var blue: vec2<f32> = p + dist * 0.5;
    var center: vec4<f32> = mix(g_from(green), g_to(green), frame.progress);
    return vec4<f32>(mix(g_from(red), g_to(red), frame.progress).x, center.y, mix(g_from(blue), g_to(blue), frame.progress).z, center.w);
}
