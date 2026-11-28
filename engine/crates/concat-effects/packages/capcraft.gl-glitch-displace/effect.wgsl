// Glitch Displace: ported from gl-transitions `GlitchDisplace.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: Matt DesLauriers. Licence: MIT; see THIRD_PARTY_NOTICES.
// Blocks of the image are displaced in a glitch that flashes into the incoming image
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


fn g_random(co_in: vec2<f32>) -> f32 {
    var co: vec2<f32> = co_in;
    var a: f32 = 12.9898;
    var b: f32 = 78.233;
    var c: f32 = 43758.5453;
    var dt: f32 = dot(co.xy, vec2<f32>(a, b));
    var sn: f32 = ((dt) - (3.14) * floor((dt) / (3.14)));
    return fract(sin(sn) * c);
}

fn g_voronoi(x_in: vec2<f32>) -> f32 {
    var x: vec2<f32> = x_in;
    var p: vec2<f32> = floor(x);
    var f: vec2<f32> = fract(x);
    var res: f32 = 8.0;
    for (var j: f32 = -1.0; j <= 1.0; j += 1.0) {
        for (var i: f32 = -1.0; i <= 1.0; i += 1.0) {
            var b: vec2<f32> = vec2<f32>(i, j);
            var r: vec2<f32> = b - f + g_random(p + b);
            var d: f32 = dot(r, r);
            res = min(res, d);
        }
    }
    return sqrt(res);
}

fn g_displace(tex_in: vec4<f32>, texCoord_in: vec2<f32>, dotDepth_in: f32, textureDepth_in: f32, strength_in: f32) -> vec2<f32> {
    var tex: vec4<f32> = tex_in;
    var texCoord: vec2<f32> = texCoord_in;
    var dotDepth: f32 = dotDepth_in;
    var textureDepth: f32 = textureDepth_in;
    var strength: f32 = strength_in;
    var b: f32 = g_voronoi(0.003 * texCoord + 2.0);
    var g: f32 = g_voronoi(0.2 * texCoord);
    var r: f32 = g_voronoi(texCoord - 1.0);
    var dt: vec4<f32> = tex * 1.0;
    var dis: vec4<f32> = dt * dotDepth + 1.0 - tex * textureDepth;
    dis.x = dis.x - 1.0 + textureDepth * dotDepth;
    dis.y = dis.y - 1.0 + textureDepth * dotDepth;
    dis.x *= strength;
    dis.y *= strength;
    var res_uv: vec2<f32> = texCoord;
    res_uv.x = res_uv.x + dis.x - 0.0;
    res_uv.y = res_uv.y + dis.y;
    return res_uv;
}

fn g_ease1(t_in: f32) -> f32 {
    var t: f32 = t_in;
    return select(select(-0.5 * pow(2.0, 10.0 - (t * 20.0)) + 1.0, 0.5 * pow(2.0, (20.0 * t) - 10.0), t < 0.5), t, t == 0.0 || t == 1.0);
}

fn g_ease2(t_in: f32) -> f32 {
    var t: f32 = t_in;
    return select(1.0 - pow(2.0, -10.0 * t), t, t == 1.0);
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var p: vec2<f32> = uv.xy / vec2<f32>(1.0).xy;
    var color1: vec4<f32> = g_from(p);
    var color2: vec4<f32> = g_to(p);
    var disp: vec2<f32> = g_displace(color1, p, 0.33, 0.7, 1.0 - g_ease1(frame.progress));
    var disp2: vec2<f32> = g_displace(color2, p, 0.33, 0.5, g_ease2(frame.progress));
    var dColor1: vec4<f32> = g_to(disp);
    var dColor2: vec4<f32> = g_from(disp2);
    var val: f32 = g_ease1(frame.progress);
    var gray: vec3<f32> = vec3<f32>(dot(min(dColor2, dColor1).xyz, vec3<f32>(0.299, 0.587, 0.114)));
    dColor2 = vec4<f32>(gray * 2.0, dColor2.w);
    color1 = mix(color1, dColor2, smoothstep(0.0, 0.5, frame.progress));
    color2 = mix(color2, dColor1, smoothstep(1.0, 0.5, frame.progress));
    return mix(color1, color2, val);
}
