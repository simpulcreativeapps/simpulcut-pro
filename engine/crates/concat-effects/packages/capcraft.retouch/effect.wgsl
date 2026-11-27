// Studio Retouch 2.0 — Real-time 60 FPS GPUPixel-inspired 9-tap Bilinear YCbCr Surface Blur,
// Gustafsson C2 Liquify Mesh Warp, and Soft-Feathered Facial / Makeup / Hair / Body Zones.
// Notice: Based on GPUPixel (https://github.com/pixpark/gpupixel, Apache-2.0) and
// GPUImage / Brad Larson bilateral surface blur principles.

struct Params {
    soften: f32,
    brighten: f32,
    glow: f32,
    skin_tone: f32,
    dark_circle: f32,
    wrinkle: f32,
    eye_bright: f32,
    teeth_white: f32,
    face_slim: f32,
    v_shape: f32,
    jaw: f32,
    cheekbone: f32,
    chin: f32,
    eye_size: f32,
    nose_slim: f32,
    mouth_shape: f32,
    lipstick: f32,
    lip_hue: f32,
    blush: f32,
    contour: f32,
    hair_color: f32,
    hair_hue: f32,
    waist_slim: f32,
    leg_length: f32,
    head_small: f32,
    face_x: f32,
    face_y: f32,
    face_rx: f32,
    face_ry: f32,
    eye_dist: f32,
    mouth_y: f32,
    face_mask_strict: f32,
}

fn retouch_ycbcr(c: vec3<f32>) -> vec3<f32> {
    let y = dot(c, vec3<f32>(0.299, 0.587, 0.114));
    let cb = 0.5 + (c.b - y) * 0.564;
    let cr = 0.5 + (c.r - y) * 0.713;
    return vec3<f32>(y, cb, cr);
}

// Smooth YCbCr 2D Gaussian skin chromaticity probability (zero binary RGB step branches).
// Preserves non-skin neutral grey, HDR highlights (>1.0), pure primary red/blue fixtures untouched.
fn retouch_skin(c: vec3<f32>) -> f32 {
    if (any(c > vec3<f32>(1.0)) || any(c < vec3<f32>(0.0))) {
        return 0.0;
    }
    let hi = max(c.r, max(c.g, c.b));
    let lo = min(c.r, min(c.g, c.b));
    let sat = (hi - lo) / max(hi, 0.0001);

    let ycc = retouch_ycbcr(c);
    let y_luma = ycc.x;
    let cb = ycc.y;
    let cr = ycc.z;

    // 2D Gaussian around human skin chromaticity cluster in YCbCr (Cb ~ 0.43, Cr ~ 0.60)
    let d_cb = (cb - 0.43) / 0.075;
    let d_cr = (cr - 0.60) / 0.085;
    let chroma_gauss = exp(-0.5 * (d_cb * d_cb + d_cr * d_cr));

    // Smooth saturation, luminance, and warm-ordering guards (zero hard branch steps on skin)
    let sat_gate = smoothstep(0.10, 0.18, sat) * (1.0 - smoothstep(0.60, 0.72, sat));
    let luma_gate = smoothstep(0.06, 0.20, y_luma) * (1.0 - smoothstep(0.92, 0.995, y_luma));
    let warm_gate = smoothstep(-0.01, 0.025, c.r - c.g) * smoothstep(-0.015, 0.025, c.g - c.b);

    return clamp(chroma_gauss * sat_gate * luma_gate * warm_gate, 0.0, 1.0);
}

// Smooth chromaticity probability for facial features (eyes, lips, teeth, hair)
// so neutral grey, HDR highlights (>1.0), blue, and pure vivid red fixtures remain 0.0.
fn retouch_warm_feature(c: vec3<f32>) -> f32 {
    if (any(c > vec3<f32>(1.0)) || any(c < vec3<f32>(0.0))) {
        return 0.0;
    }
    let hi = max(c.r, max(c.g, c.b));
    let lo = min(c.r, min(c.g, c.b));
    let sat = (hi - lo) / max(hi, 0.0001);
    let y_luma = dot(c, vec3<f32>(0.299, 0.587, 0.114));

    let sat_gate = smoothstep(0.04, 0.12, sat) * (1.0 - smoothstep(0.74, 0.86, sat));
    let warm_gate = smoothstep(0.0, 0.025, c.r - c.b);
    let luma_gate = smoothstep(0.05, 0.16, y_luma);
    return clamp(sat_gate * warm_gate * luma_gate, 0.0, 1.0);
}

// Convert hue angle in degrees [0..360] to normalized RGB tint vector
fn retouch_hue_rgb(hue_deg: f32, sat: f32, val: f32) -> vec3<f32> {
    let h = fract(hue_deg / 360.0) * 6.0;
    let r = clamp(abs(h - 3.0) - 1.0, 0.0, 1.0);
    let g = clamp(2.0 - abs(h - 2.0), 0.0, 1.0);
    let b = clamp(2.0 - abs(h - 4.0), 0.0, 1.0);
    return mix(vec3<f32>(val), vec3<f32>(r, g, b) * val, sat);
}

// Soft Gaussian spatial zone with wide feathered falloff (exp(-r2 * 1.15)) — zero circular rings.
fn retouch_soft_zone(p: vec2<f32>, center: vec2<f32>, radii: vec2<f32>) -> f32 {
    let d = (p - center) / max(radii, vec2<f32>(0.001));
    let r2 = dot(d, d);
    if (r2 >= 3.5) {
        return 0.0;
    }
    let g = exp(-r2 * 1.15);
    let edge = 1.0 - smoothstep(1.8, 3.5, r2);
    return g * edge;
}

// Andreas Gustafsson interactive image warping: local C2 quintic radial scale (pull/push)
fn gustafsson_radial(p: vec2<f32>, center: vec2<f32>, radius: f32, strength: f32, aspect: f32) -> vec2<f32> {
    let diff = vec2<f32>((p.x - center.x) * aspect, p.y - center.y);
    let r2 = dot(diff, diff);
    let r_max2 = radius * radius;
    if (r2 >= r_max2 || r_max2 <= 0.00001) {
        return vec2<f32>(0.0);
    }
    let f = 1.0 - r2 / r_max2;
    let w = f * f * f;
    return -vec2<f32>(diff.x / max(aspect, 0.001), diff.y) * (strength * w);
}

// Andreas Gustafsson local C2 quintic translation warp
fn gustafsson_translate(p: vec2<f32>, center: vec2<f32>, radius: f32, delta: vec2<f32>, aspect: f32) -> vec2<f32> {
    let diff = vec2<f32>((p.x - center.x) * aspect, p.y - center.y);
    let r2 = dot(diff, diff);
    let r_max2 = radius * radius;
    if (r2 >= r_max2 || r_max2 <= 0.00001) {
        return vec2<f32>(0.0);
    }
    let f = 1.0 - r2 / r_max2;
    let w = f * f * f;
    return -delta * w;
}

fn effect(uv: vec2<f32>) -> vec4<f32> {
    let aspect = max(frame.size.x, 1.0) / max(frame.size.y, 1.0);

    // Anchor landmarks from user / FaceDetector normalized [0..1]
    let fc = vec2<f32>(params.face_x * 0.01, params.face_y * 0.01);
    let fr = vec2<f32>(max(params.face_rx * 0.01, 0.06), max(params.face_ry * 0.01, 0.08));
    let eye_dx = max(params.eye_dist * 0.01, 0.03);
    let eye_y = fc.y - fr.y * 0.14;
    let left_eye = vec2<f32>(fc.x - eye_dx, eye_y);
    let right_eye = vec2<f32>(fc.x + eye_dx, eye_y);
    let nose_c = vec2<f32>(fc.x, fc.y + fr.y * 0.08);
    let mouth_c = vec2<f32>(fc.x, fc.y + max(params.mouth_y * 0.01, fr.y * 0.32));
    let chin_c = vec2<f32>(fc.x, fc.y + fr.y * 0.88);
    let left_cheek = vec2<f32>(fc.x - fr.x * 0.72, fc.y + fr.y * 0.22);
    let right_cheek = vec2<f32>(fc.x + fr.x * 0.72, fc.y + fr.y * 0.22);
    let left_jaw = vec2<f32>(fc.x - fr.x * 0.78, fc.y + fr.y * 0.62);
    let right_jaw = vec2<f32>(fc.x + fr.x * 0.78, fc.y + fr.y * 0.62);

    // 1. Liquify Geometric Mesh Warp (Face Reshape + Body Proportions in UV domain)
    let face_slim = params.face_slim * 0.01;
    let v_shape = params.v_shape * 0.01;
    let jaw_taper = params.jaw * 0.01;
    let cheekbone = params.cheekbone * 0.01;
    let chin_len = params.chin * 0.01;
    let eye_size = params.eye_size * 0.01;
    let nose_slim = params.nose_slim * 0.01;
    let mouth_sz = params.mouth_shape * 0.01;
    let waist_slim = params.waist_slim * 0.01;
    let leg_length = params.leg_length * 0.01;
    let head_small = params.head_small * 0.01;

    var warped_uv = uv;
    let has_warp = abs(face_slim) + abs(v_shape) + abs(jaw_taper) + abs(cheekbone)
        + abs(chin_len) + abs(eye_size) + abs(nose_slim) + abs(mouth_sz)
        + abs(waist_slim) + abs(leg_length) + abs(head_small) > 0.001;

    if (has_warp) {
        var disp = vec2<f32>(0.0);
        let r_face = max(fr.x * aspect, fr.y);

        // Head small: gentle global radial contraction around face center
        if (abs(head_small) > 0.001) {
            disp += gustafsson_radial(uv, fc, r_face * 1.85, -head_small * 0.11, aspect);
        }

        // Slim face: pull left/right cheeks inward toward face center
        if (abs(face_slim) > 0.001) {
            let pull_x = face_slim * fr.x * 0.14;
            disp += gustafsson_translate(uv, left_cheek, r_face * 0.78, vec2<f32>(pull_x, -pull_x * 0.15), aspect);
            disp += gustafsson_translate(uv, right_cheek, r_face * 0.78, vec2<f32>(-pull_x, -pull_x * 0.15), aspect);
        }

        // Cheekbones lift & sculpt
        if (abs(cheekbone) > 0.001) {
            let cb_pull = cheekbone * fr.x * 0.11;
            disp += gustafsson_translate(uv, left_cheek, r_face * 0.65, vec2<f32>(cb_pull, -cb_pull * 0.45), aspect);
            disp += gustafsson_translate(uv, right_cheek, r_face * 0.65, vec2<f32>(-cb_pull, -cb_pull * 0.45), aspect);
        }

        // V-shape & Jawline taper: pull lower jawline inward and slightly upward
        let total_jaw = v_shape + jaw_taper;
        if (abs(total_jaw) > 0.001) {
            let v_pull = total_jaw * fr.x * 0.14;
            disp += gustafsson_translate(uv, left_jaw, r_face * 0.72, vec2<f32>(v_pull, -v_pull * 0.35), aspect);
            disp += gustafsson_translate(uv, right_jaw, r_face * 0.72, vec2<f32>(-v_pull, -v_pull * 0.35), aspect);
        }

        // Chin length (-50..50): vertical shift at chin tip
        if (abs(chin_len) > 0.001) {
            disp += gustafsson_translate(uv, chin_c, r_face * 0.65, vec2<f32>(0.0, chin_len * fr.y * 0.16), aspect);
        }

        // Big Eyes (0..100): local radial magnification around each eye
        if (abs(eye_size) > 0.001) {
            let r_eye = max(eye_dx * aspect * 0.95, 0.045);
            disp += gustafsson_radial(uv, left_eye, r_eye, eye_size * 0.22, aspect);
            disp += gustafsson_radial(uv, right_eye, r_eye, eye_size * 0.22, aspect);
        }

        // Nose slim: pull left/right alar wings toward nasal bridge
        if (abs(nose_slim) > 0.001) {
            let r_nose = max(eye_dx * aspect * 0.65, 0.035);
            let n_left = vec2<f32>(nose_c.x - eye_dx * 0.35, nose_c.y + fr.y * 0.06);
            let n_right = vec2<f32>(nose_c.x + eye_dx * 0.35, nose_c.y + fr.y * 0.06);
            let nx = nose_slim * eye_dx * 0.14;
            disp += gustafsson_translate(uv, n_left, r_nose, vec2<f32>(nx, 0.0), aspect);
            disp += gustafsson_translate(uv, n_right, r_nose, vec2<f32>(-nx, 0.0), aspect);
        }

        // Lips / Mouth shape (-50..50): radial scale around mouth center
        if (abs(mouth_sz) > 0.001) {
            let r_mouth = max(eye_dx * aspect * 0.95, 0.05);
            disp += gustafsson_radial(uv, mouth_c, r_mouth, mouth_sz * 0.28, aspect);
        }

        // Slim Waist (0..100): smooth horizontal pinch below torso midpoint
        if (abs(waist_slim) > 0.001) {
            let waist_y = clamp(fc.y + fr.y * 2.1, 0.45, 0.78);
            let dy_w = (uv.y - waist_y) / 0.22;
            let w_band = exp(-dy_w * dy_w * 1.5);
            let dx_w = uv.x - fc.x;
            let x_falloff = exp(-(dx_w * dx_w) / 0.14);
            disp.x += dx_w * (waist_slim * 0.14 * w_band * x_falloff);
        }

        // Long Legs (0..100): smooth vertical stretch in lower frame region
        if (abs(leg_length) > 0.001) {
            let leg_start = clamp(fc.y + fr.y * 2.4, 0.55, 0.80);
            let t_leg = smoothstep(leg_start - 0.10, 0.98, uv.y) * (1.0 - smoothstep(0.90, 1.0, uv.y));
            disp.y -= leg_length * 0.065 * t_leg;
        }

        warped_uv = clamp(uv + disp, vec2<f32>(0.001), vec2<f32>(0.999));
    }

    let c = sample(warped_uv);

    // 2. Spatial Face Oval Gate (ultra-wide feathered oval when face_mask_strict > 0)
    let strict = params.face_mask_strict * 0.01;
    let oval_d = length((warped_uv - fc) / fr);
    let face_oval = 1.0 - smoothstep(0.65, 1.85, oval_d);
    let spatial_gate = mix(1.0, face_oval, strict);

    let skin = retouch_skin(c.rgb) * spatial_gate;
    let feat_gate = retouch_warm_feature(c.rgb) * spatial_gate;

    // 3. Real-time 60 FPS 9-tap Resolution-Adaptive Bilinear Surface Blur + High-Pass Micro-Texture
    let smooth_amt = params.soften * 0.01;
    let brighten_amt = params.brighten * 0.01;
    let glow_amt = params.glow * 0.01;
    let tone_amt = params.skin_tone * 0.01;
    let dark_circles = params.dark_circle * 0.01;
    let smile_lines = params.wrinkle * 0.01;

    var soft = c.rgb;
    var local_mean = c.rgb;
    let need_blur = (smooth_amt + glow_amt + dark_circles + smile_lines > 0.001)
        && (skin > 0.001 || feat_gate > 0.001);

    if (need_blur) {
        let step = texel();
        let px_scale = clamp(min(frame.size.x, frame.size.y) / 720.0, 0.75, 2.2);
        let d1 = step * (1.25 * px_scale);
        let d2 = step * (2.50 * px_scale);

        let c_ycc = retouch_ycbcr(c.rgb);

        // 8 bilinear hardware-interpolated surrounding taps (inner diagonal ring + outer cardinal ring)
        let s0 = sample(warped_uv + vec2<f32>(-d1.x, -d1.y)).rgb;
        let s1 = sample(warped_uv + vec2<f32>( d1.x, -d1.y)).rgb;
        let s2 = sample(warped_uv + vec2<f32>(-d1.x,  d1.y)).rgb;
        let s3 = sample(warped_uv + vec2<f32>( d1.x,  d1.y)).rgb;
        let s4 = sample(warped_uv + vec2<f32>( 0.0,  -d2.y)).rgb;
        let s5 = sample(warped_uv + vec2<f32>(-d2.x,  0.0 )).rgb;
        let s6 = sample(warped_uv + vec2<f32>( d2.x,  0.0 )).rgb;
        let s7 = sample(warped_uv + vec2<f32>( 0.0,   d2.y)).rgb;

        local_mean = (c.rgb + s0 + s1 + s2 + s3 + s4 + s5 + s6 + s7) / 9.0;

        var sum = c.rgb * 1.4;
        var w_total = 1.4;

        let ycc0 = retouch_ycbcr(s0);
        let dy0 = ycc0.x - c_ycc.x;
        let dc0 = ycc0.yz - c_ycc.yz;
        let w0 = 0.85 * exp(-(dy0 * dy0 / 0.018 + dot(dc0, dc0) / 0.009));
        sum += s0 * w0;
        w_total += w0;

        let ycc1 = retouch_ycbcr(s1);
        let dy1 = ycc1.x - c_ycc.x;
        let dc1 = ycc1.yz - c_ycc.yz;
        let w1 = 0.85 * exp(-(dy1 * dy1 / 0.018 + dot(dc1, dc1) / 0.009));
        sum += s1 * w1;
        w_total += w1;

        let ycc2 = retouch_ycbcr(s2);
        let dy2 = ycc2.x - c_ycc.x;
        let dc2 = ycc2.yz - c_ycc.yz;
        let w2 = 0.85 * exp(-(dy2 * dy2 / 0.018 + dot(dc2, dc2) / 0.009));
        sum += s2 * w2;
        w_total += w2;

        let ycc3 = retouch_ycbcr(s3);
        let dy3 = ycc3.x - c_ycc.x;
        let dc3 = ycc3.yz - c_ycc.yz;
        let w3 = 0.85 * exp(-(dy3 * dy3 / 0.018 + dot(dc3, dc3) / 0.009));
        sum += s3 * w3;
        w_total += w3;

        let ycc4 = retouch_ycbcr(s4);
        let dy4 = ycc4.x - c_ycc.x;
        let dc4 = ycc4.yz - c_ycc.yz;
        let w4 = 0.55 * exp(-(dy4 * dy4 / 0.018 + dot(dc4, dc4) / 0.009));
        sum += s4 * w4;
        w_total += w4;

        let ycc5 = retouch_ycbcr(s5);
        let dy5 = ycc5.x - c_ycc.x;
        let dc5 = ycc5.yz - c_ycc.yz;
        let w5 = 0.55 * exp(-(dy5 * dy5 / 0.018 + dot(dc5, dc5) / 0.009));
        sum += s5 * w5;
        w_total += w5;

        let ycc6 = retouch_ycbcr(s6);
        let dy6 = ycc6.x - c_ycc.x;
        let dc6 = ycc6.yz - c_ycc.yz;
        let w6 = 0.55 * exp(-(dy6 * dy6 / 0.018 + dot(dc6, dc6) / 0.009));
        sum += s6 * w6;
        w_total += w6;

        let ycc7 = retouch_ycbcr(s7);
        let dy7 = ycc7.x - c_ycc.x;
        let dc7 = ycc7.yz - c_ycc.yz;
        let w7 = 0.55 * exp(-(dy7 * dy7 / 0.018 + dot(dc7, dc7) / 0.009));
        sum += s7 * w7;
        w_total += w7;

        let blur_rgb = sum / w_total;
        // High-pass micro-texture retention prevents waxy/plastic skin while smoothing blotches
        let micro_detail = clamp(c.rgb - blur_rgb, vec3<f32>(-0.045), vec3<f32>(0.045)) * 0.16;
        soft = blur_rgb + micro_detail;
    }

    var rgb = mix(c.rgb, soft, smooth_amt * 0.84 * skin);

    // Under-eye Dark Circles concealer: shadow-gated soft lift in left/right infraorbital crescents
    if (dark_circles > 0.001 && skin > 0.001) {
        let u_left = vec2<f32>(left_eye.x, left_eye.y + fr.y * 0.14);
        let u_right = vec2<f32>(right_eye.x, right_eye.y + fr.y * 0.14);
        let u_radii = vec2<f32>(eye_dx * 0.75, fr.y * 0.18);
        let u_mask = clamp(
            retouch_soft_zone(warped_uv, u_left, u_radii) + retouch_soft_zone(warped_uv, u_right, u_radii),
            0.0,
            1.0
        ) * skin;
        let shadow_dip = clamp((luma(local_mean) - luma(rgb) + 0.04) * 4.5, 0.0, 1.0);
        let lift_target = mix(rgb, soft, 0.65) + vec3<f32>(0.045, 0.036, 0.026);
        rgb = mix(rgb, lift_target, dark_circles * u_mask * shadow_dip * 0.78);
    }

    // Nasolabial Smile Lines (wrinkle) softener: shadow-fold smoothing lateral to nose/mouth
    if (smile_lines > 0.001 && skin > 0.001) {
        let nl_left = vec2<f32>(fc.x - eye_dx * 0.58, (nose_c.y + mouth_c.y) * 0.5);
        let nl_right = vec2<f32>(fc.x + eye_dx * 0.58, (nose_c.y + mouth_c.y) * 0.5);
        let nl_radii = vec2<f32>(eye_dx * 0.48, fr.y * 0.25);
        let nl_mask = clamp(
            retouch_soft_zone(warped_uv, nl_left, nl_radii) + retouch_soft_zone(warped_uv, nl_right, nl_radii),
            0.0,
            1.0
        ) * skin;
        let fold_dip = clamp((luma(local_mean) - luma(rgb) + 0.03) * 5.0, 0.0, 1.0);
        rgb = mix(rgb, soft + vec3<f32>(0.028, 0.022, 0.018), smile_lines * nl_mask * fold_dip * 0.82);
    }

    // Skin Brighten (luminous soft lift)
    if (brighten_amt > 0.001 && skin > 0.001) {
        let y = max(luma(rgb), 0.0001);
        let lifted = pow(clamp(y, 0.0, 1.0), 1.0 - brighten_amt * 0.24);
        rgb = mix(rgb, clamp(rgb * (lifted / y), vec3<f32>(0.0), vec3<f32>(1.0)), skin);
    }

    // Skin Glow (soft-light radiance + gentle highlight bloom on skin)
    if (glow_amt > 0.001 && skin > 0.001) {
        let bloom = mix(rgb, soft, 0.55) * 1.12;
        rgb = mix(rgb, clamp(bloom, vec3<f32>(0.0), vec3<f32>(1.0)), glow_amt * 0.45 * skin);
    }

    // Skin Tone Warmth (-50 cool porcelain .. +50 golden warmth)
    if (abs(tone_amt) > 0.001 && skin > 0.001) {
        let shift = vec3<f32>(0.075, 0.018, -0.075) * tone_amt;
        rgb = clamp(rgb + shift * skin, vec3<f32>(0.0), vec3<f32>(1.0));
    }

    // 4. Eyes, Teeth, Makeup & Hair Studio Enhancements
    let bright_eyes = params.eye_bright * 0.01;
    if (bright_eyes > 0.001 && feat_gate > 0.001) {
        let e_radii = vec2<f32>(eye_dx * 0.65, fr.y * 0.17);
        let e_mask = clamp(
            retouch_soft_zone(warped_uv, left_eye, e_radii) + retouch_soft_zone(warped_uv, right_eye, e_radii),
            0.0,
            1.0
        ) * feat_gate;
        let detail = c.rgb - local_mean;
        let iris_boost = clamp(rgb * (1.0 + 0.14 * bright_eyes) + detail * (0.45 * bright_eyes), vec3<f32>(0.0), vec3<f32>(1.0));
        rgb = mix(rgb, iris_boost, e_mask);
    }

    // Teeth Whitening: target low-saturation warm-yellow pixels inside mouth zone
    let teeth_whiten = params.teeth_white * 0.01;
    if (teeth_whiten > 0.001 && feat_gate > 0.001) {
        let m_mask = retouch_soft_zone(warped_uv, mouth_c, vec2<f32>(eye_dx * 0.74, fr.y * 0.20)) * feat_gate;
        if (m_mask > 0.001) {
            let y = luma(rgb);
            let hi = max(rgb.r, max(rgb.g, rgb.b));
            let lo = min(rgb.r, min(rgb.g, rgb.b));
            let sat = (hi - lo) / max(hi, 0.0001);
            let enamel_gate = smoothstep(0.22, 0.45, y) * (1.0 - smoothstep(0.22, 0.48, sat));
            let neutral_white = mix(rgb, vec3<f32>(y), 0.55) * 1.14;
            rgb = mix(rgb, clamp(neutral_white, vec3<f32>(0.0), vec3<f32>(1.0)), teeth_whiten * m_mask * enamel_gate);
        }
    }

    // Lipstick & Lip Tint (continuous hue in degrees via lip_hue)
    let lip_amt = params.lipstick * 0.01;
    if (lip_amt > 0.001 && feat_gate > 0.001) {
        let lip_zone = retouch_soft_zone(warped_uv, mouth_c, vec2<f32>(eye_dx * 0.70, fr.y * 0.18)) * feat_gate;
        if (lip_zone > 0.001) {
            let ycc_lip = retouch_ycbcr(rgb);
            let redness = smoothstep(0.53, 0.62, ycc_lip.z);
            let lip_tint = retouch_hue_rgb(params.lip_hue, 0.72, 0.85);
            let lum = clamp(luma(rgb) * 1.15 + 0.12, 0.15, 1.0);
            let tinted = mix(rgb, lip_tint * lum, 0.62);
            rgb = mix(rgb, clamp(tinted, vec3<f32>(0.0), vec3<f32>(1.0)), lip_amt * lip_zone * redness);
        }
    }

    // Cheek Blush (soft rose-peach glow across left/right malar cheek apples)
    let blush_amt = params.blush * 0.01;
    if (blush_amt > 0.001 && skin > 0.001) {
        let b_left = vec2<f32>(fc.x - fr.x * 0.54, fc.y + fr.y * 0.16);
        let b_right = vec2<f32>(fc.x + fr.x * 0.54, fc.y + fr.y * 0.16);
        let b_radii = vec2<f32>(fr.x * 0.44, fr.y * 0.28);
        let b_mask = clamp(
            retouch_soft_zone(warped_uv, b_left, b_radii) + retouch_soft_zone(warped_uv, b_right, b_radii),
            0.0,
            1.0
        ) * skin;
        let blush_color = vec3<f32>(rgb.r + 0.065, rgb.g - 0.012, rgb.b - 0.008);
        rgb = mix(rgb, clamp(blush_color, vec3<f32>(0.0), vec3<f32>(1.0)), blush_amt * b_mask * 0.65);
    }

    // 3D Face Contour & T-Zone Highlight
    let contour_amt = params.contour * 0.01;
    if (contour_amt > 0.001 && skin > 0.001) {
        let hi_bridge = retouch_soft_zone(warped_uv, vec2<f32>(fc.x, fc.y - fr.y * 0.06), vec2<f32>(eye_dx * 0.28, fr.y * 0.36));
        let hi_forehead = retouch_soft_zone(warped_uv, vec2<f32>(fc.x, fc.y - fr.y * 0.48), vec2<f32>(fr.x * 0.46, fr.y * 0.22));
        let hi_chin = retouch_soft_zone(warped_uv, vec2<f32>(fc.x, fc.y + fr.y * 0.68), vec2<f32>(fr.x * 0.28, fr.y * 0.16));
        let hi_mask = clamp(hi_bridge + hi_forehead * 0.7 + hi_chin * 0.6, 0.0, 1.0) * skin;

        let sh_left = retouch_soft_zone(warped_uv, vec2<f32>(fc.x - fr.x * 0.80, fc.y + fr.y * 0.28), vec2<f32>(fr.x * 0.36, fr.y * 0.38));
        let sh_right = retouch_soft_zone(warped_uv, vec2<f32>(fc.x + fr.x * 0.80, fc.y + fr.y * 0.28), vec2<f32>(fr.x * 0.36, fr.y * 0.38));
        let sh_mask = clamp(sh_left + sh_right, 0.0, 1.0) * skin;

        rgb = clamp(
            rgb * (1.0 + hi_mask * contour_amt * 0.14 - sh_mask * contour_amt * 0.15),
            vec3<f32>(0.0),
            vec3<f32>(1.0)
        );
    }

    // Hair Color Tint (continuous hue in degrees via hair_hue, crown & lateral halo outside face skin)
    let hair_amt = params.hair_color * 0.01;
    if (hair_amt > 0.001 && feat_gate > 0.001) {
        let hair_outer = retouch_soft_zone(warped_uv, vec2<f32>(fc.x, fc.y - fr.y * 0.28), vec2<f32>(fr.x * 1.55, fr.y * 1.48));
        let hair_mask = clamp(hair_outer * (1.0 - face_oval * 0.85) * (1.0 - skin), 0.0, 1.0) * retouch_warm_feature(c.rgb);
        if (hair_mask > 0.001) {
            let h_tint = retouch_hue_rgb(params.hair_hue, 0.65, 0.78);
            let h_lum = clamp(luma(rgb) * 1.35 + 0.06, 0.08, 1.0);
            let dyed = mix(rgb, h_tint * h_lum, 0.60);
            rgb = mix(rgb, clamp(dyed, vec3<f32>(0.0), vec3<f32>(1.0)), hair_amt * hair_mask);
        }
    }

    return vec4<f32>(rgb, c.a);
}
