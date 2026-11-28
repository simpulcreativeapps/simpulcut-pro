// Book Page: ported from gl-transitions `BookFlip.glsl`
// (https://github.com/gl-transitions/gl-transitions, commit e7140d3c7d01c1204bab37470716024b939d2d8a).
// Original author: hong. Licence: MIT; see THIRD_PARTY_NOTICES.
// The right half of the outgoing image is a book page that turns over from right to left on the spine at the middle of the frame, curling near its free edge, its back bringing the left half of the incoming image
// Ported to WGSL for SimpulCut by tools/port.py; the port is AGPL-3.0-or-later,
// the original MIT.
struct Params { perspective: f32, shading: f32, curl: f32 }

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
const g_EDGE: f32 = 0.0015;
const g_CURL_PART: f32 = 0.45;
const g_LIGHT: vec2<f32> = vec2<f32>(-0.447214, 0.894427);
fn g_cross2(a_in: vec2<f32>, b_in: vec2<f32>) -> f32 {
    var a: vec2<f32> = a_in;
    var b: vec2<f32> = b_in;
    return a.x * b.y - a.y * b.x;
}

fn g_pageAngle() -> f32 {
    var p: f32 = clamp(frame.progress, 0.0, 1.0);
    return g_PI * p * (0.35 + p * (1.95 - 1.3 * p));
}

fn g_hitPage(eye_in: vec2<f32>, dir_in: vec2<f32>, a_in: f32, k_in: f32, straight_in: f32, c_in: vec2<f32>, w_in: f32) -> vec3<f32> {
    var eye: vec2<f32> = eye_in;
    var dir: vec2<f32> = dir_in;
    var a: f32 = a_in;
    var k: f32 = k_in;
    var straight: f32 = straight_in;
    var c: vec2<f32> = c_in;
    var w: f32 = w_in;
    var best: vec3<f32> = vec3<f32>(-1.0, 0.0, 0.0);
    var d: vec2<f32> = vec2<f32>(cos(a), sin(a));
    var den: f32 = g_cross2(d, dir);
    if (abs(den) > 1e-7) {
        var u: f32 = g_cross2(eye, dir) / den;
        var t: f32 = g_cross2(eye, d) / den;
        if (t > 0.0 && u >= 0.0 && u <= straight) {
            best = vec3<f32>(t, u, a);
        }
    }
    if (k != 0.0) {
        var r: f32 = 1.0 / k;
        var oc: vec2<f32> = eye - c;
        var qa: f32 = dot(dir, dir);
        var qb: f32 = dot(oc, dir);
        var disc: f32 = qb * qb - qa * (dot(oc, oc) - r * r);
        if (disc >= 0.0) {
            var sq: f32 = sqrt(disc);
            for (var i: i32 = 0; i < 2; i++) {
                var t: f32 = (-qb + (select(sq, -sq, i == 0))) / qa;
                if (t > 0.0 && (best.x < 0.0 || t < best.x)) {
                    var v: vec2<f32> = (oc + t * dir) * k;
                    var db: f32 = atan2(v.x, -v.y) - a;
                    db -= 2.0 * g_PI * floor((db + g_PI) / (2.0 * g_PI));
                    var s: f32 = db / k;
                    if (s >= 0.0 && s <= w - straight) {
                        best = vec3<f32>(t, straight + s, a + db);
                    }
                }
            }
        }
    }
    return best;
}

fn g_curlPoint(c_in: vec2<f32>, k_in: f32, b_in: f32) -> vec2<f32> {
    var c: vec2<f32> = c_in;
    var k: f32 = k_in;
    var b: f32 = b_in;
    return c + vec2<f32>(sin(b), -cos(b)) / k;
}

fn transition(uv_in: vec2<f32>, progress_in: f32) -> vec4<f32> {
    var uv: vec2<f32> = vec2<f32>(uv_in.x, 1.0 - uv_in.y);
    var a: f32 = g_pageAngle();
    var lift: f32 = sin(a);
    var w: f32 = 0.5 * g_ratio();
    var x: f32 = uv.x * g_ratio() - w;
    var dist: f32 = w * (1.0 + 1.5 / max(params.perspective, 0.01));
    var eye: vec2<f32> = vec2<f32>(0.0, dist);
    var dir: vec2<f32> = vec2<f32>(x, -dist);
    var d: vec2<f32> = vec2<f32>(cos(a), sin(a));
    var k: f32 = -clamp(params.curl, 0.0, 1.0) * lift / (g_CURL_PART * w);
    if (abs(k) * g_CURL_PART * w <= 1e-4) {
        k = 0.0;
    }
    var straight: f32 = select(w, (1.0 - g_CURL_PART) * w, k != 0.0);
    var c: vec2<f32> = straight * d + vec2<f32>(-d.y, d.x) / (select(1.0, k, k != 0.0));
    var bend: vec2<f32> = straight * d;
    var middle: vec2<f32> = select(bend, g_curlPoint(c, k, a + 0.5 * k * (w - straight)), k != 0.0);
    var edge: vec2<f32> = select(bend, g_curlPoint(c, k, a + k * (w - straight)), k != 0.0);
    var aa: f32 = g_EDGE * min(20.0 * lift, 1.0);
    var img: vec4<f32> = vec4<f32>(0.0);
    var m: f32 = 0.0;
    var hit: vec3<f32> = g_hitPage(eye, dir, a, k, straight, c, w);
    if (hit.x > 0.0) {
        var t: f32 = hit.x;
        var u: f32 = hit.y;
        var b: f32 = hit.z;
        var pt: vec2<f32> = eye + t * dir;
        var y: f32 = clamp(0.5 + (uv.y - 0.5) * t, 0.0, 1.0);
        var edgeX: f32 = edge.x * dist / max(dist - edge.y, 1e-4);
        m = select(1.0, clamp(abs(x - edgeX) / aa, 0.0, 1.0), aa > 0.0 && u > (select(0.5 * w, straight, k != 0.0)));
        var normal: vec2<f32> = vec2<f32>(-sin(b), cos(b));
        var front: bool = dot(normal, eye - pt) > 0.0;
        img = select(g_to(vec2<f32>(clamp(w - u, 0.0, w) / g_ratio(), y)), g_from(vec2<f32>(clamp(w + u, w, g_ratio()) / g_ratio(), y)), front);
        var diffuse: f32 = max(dot(select(-normal, normal, front), g_LIGHT), 0.0) / g_LIGHT.y;
        var shade: f32 = mix(1.0, 0.25 + 0.75 * diffuse, params.shading);
        shade *= 1.0 - 0.35 * params.shading * lift * exp(-u / (0.04 * w));
        let sw_1 = img.xyz * (shade);
        img.x = sw_1.x;
        img.y = sw_1.y;
        img.z = sw_1.z;
        if (m >= 1.0) {
            return img;
        }
    }
    var color: vec4<f32> = select(g_to(uv), g_from(uv), x < 0.0);
    var toEdge: vec2<f32> = edge - vec2<f32>(x, 0.0);
    var cosEdge: f32 = toEdge.x / max(length(toEdge), 1e-6);
    var blocked: f32 = 0.5 * abs((select(-1.0, 1.0, x < 0.0)) - cosEdge);
    var shadow: f32 = blocked * blocked * (3.0 - 2.0 * blocked);
    var slope: f32 = -g_LIGHT.x / g_LIGHT.y;
    var reach: vec3<f32> = vec3<f32>(bend.x, middle.x, edge.x) + slope * vec3<f32>(bend.y, middle.y, edge.y);
    var lo: f32 = min(0.0, min(reach.x, min(reach.y, reach.z)));
    var hi: f32 = max(0.0, max(reach.x, max(reach.y, reach.z)));
    var soft: f32 = max(0.25 * edge.y, 1e-5);
    shadow = max(0.5 * shadow, 0.85 * clamp(min(x - lo, hi - x) / soft + 0.5, 0.0, 1.0) * min(4.0 * lift, 1.0));
    let sw_2 = color.xyz * (1.0 - params.shading * shadow);
    color.x = sw_2.x;
    color.y = sw_2.y;
    color.z = sw_2.z;
    return mix(color, img, m);
}
