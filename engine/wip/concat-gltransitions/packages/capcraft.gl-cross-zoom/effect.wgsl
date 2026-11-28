// Cross Zoom: ported from gl-transitions `CrossZoom.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: rectalogic. Licence: MIT; see THIRD_PARTY_NOTICES.
// A crossfade through a strong zoom blur
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { strength: f32 }

// ── the port's own helpers ──
// gl-transitions read the pictures with the origin at the bottom-left corner.
fn g_from(p: vec2<f32>) -> vec4<f32> {
    return from_at(vec2<f32>(p.x, 1.0 - p.y));
}

fn g_to(p: vec2<f32>) -> vec4<f32> {
    return to_at(vec2<f32>(p.x, 1.0 - p.y));
}


const g_PI: f32 = 3.141592653589793;
fn g_Linear_ease(begin_in: f32, change_in: f32, duration_in: f32, time_in: f32) -> f32 {
    var begin: f32 = begin_in;
    var change: f32 = change_in;
    var duration: f32 = duration_in;
    var time: f32 = time_in;
    return change * time / duration + begin;
}

fn g_Exponential_easeInOut(begin_in: f32, change_in: f32, duration_in: f32, time_in: f32) -> f32 {
    var begin: f32 = begin_in;
    var change: f32 = change_in;
    var duration: f32 = duration_in;
    var time: f32 = time_in;
    if (time == 0.0) {
        return begin;
    } else if (time == duration) {
        return begin + change;
    }
    time = time / (duration / 2.0);
    if (time < 1.0) {
        return change / 2.0 * pow(2.0, 10.0 * (time - 1.0)) + begin;
    }
    return change / 2.0 * (-pow(2.0, -10.0 * (time - 1.0)) + 2.0) + begin;
}

fn g_Sinusoidal_easeInOut(begin_in: f32, change_in: f32, duration_in: f32, time_in: f32) -> f32 {
    var begin: f32 = begin_in;
    var change: f32 = change_in;
    var duration: f32 = duration_in;
    var time: f32 = time_in;
    return -change / 2.0 * (cos(g_PI * time / duration) - 1.0) + begin;
}

fn g_rand(co_in: vec2<f32>) -> f32 {
    var co: vec2<f32> = co_in;
    return fract(sin(dot(co.xy, vec2<f32>(12.9898, 78.233))) * 43758.5453);
}

fn g_crossFade(uv_in: vec2<f32>, dissolve_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = uv_in;
    var dissolve: f32 = dissolve_in;
    return mix(g_from(uv), g_to(uv), dissolve);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var texCoord: vec2<f32> = uv.xy / vec2<f32>(1.0).xy;
    var center: vec2<f32> = vec2<f32>(g_Linear_ease(0.25, 0.5, 1.0, frame.progress), 0.5);
    var dissolve: f32 = g_Exponential_easeInOut(0.0, 1.0, 1.0, frame.progress);
    var strength_: f32 = g_Sinusoidal_easeInOut(0.0, params.strength, 0.5, frame.progress);
    var color: vec4<f32> = vec4<f32>(0.0);
    var total: f32 = 0.0;
    var toCenter: vec2<f32> = center - texCoord;
    var offset: f32 = g_rand(uv);
    for (var t: f32 = 0.0; t <= 40.0; t += 1.0) {
        var percent: f32 = (t + offset) / 40.0;
        var weight: f32 = 4.0 * (percent - percent * percent);
        color += g_crossFade(texCoord + toCenter * percent * strength_, dissolve) * weight;
        total += weight;
    }
    return color / total;
}
