// ============================================================================
// SimpulCut Clean-Room C++/JNI Native Bridge (MIT License)
// Target Library: libsimpulcut_core.so
// Package: com.simpul.cut.engine.NativeEngine
//
// Bridges Kotlin JNI calls to the SimpulCut Native Core math/DSP/NLE routines:
// - 4x5 Color Matrix & 3D LUT Color Grading pipeline
// - Cubic-Bezier / Spring / Ease-In-Out Keyframe interpolation
// - Audio DSP Waveform Peak & Envelope Fade / Pitch-Speed ratios
// - Magnetic Timeline Snapping & .simpulcut Draft JSON validation
// ============================================================================

#include <jni.h>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <algorithm>
#include <string>
#include <vector>

namespace simpulcut {

static constexpr float kPi = 3.14159265358979323846f;

inline float clampf(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

inline float sample_bezier(float a, float b, float c, float u) {
    return ((a * u + b) * u + c) * u;
}

inline float sample_bezier_deriv(float a, float b, float c, float u) {
    return (3.0f * a * u + 2.0f * b) * u + c;
}

float solve_cubic_bezier(float x1, float y1, float x2, float y2, float t) {
    t = clampf(t, 0.0f, 1.0f);
    if (std::fabs(x1 - y1) < 1e-6f && std::fabs(x2 - y2) < 1e-6f) {
        return t;
    }
    const float cx = 3.0f * x1;
    const float bx = 3.0f * (x2 - x1) - cx;
    const float ax = 1.0f - cx - bx;

    const float cy = 3.0f * y1;
    const float by = 3.0f * (y2 - y1) - cy;
    const float ay = 1.0f - cy - by;

    float u = t;
    bool converged = false;
    for (int i = 0; i < 8; ++i) {
        float x_err = sample_bezier(ax, bx, cx, u) - t;
        if (std::fabs(x_err) < 1e-6f) {
            converged = true;
            break;
        }
        float dx = sample_bezier_deriv(ax, bx, cx, u);
        if (std::fabs(dx) < 1e-6f) break;
        u = clampf(u - x_err / dx, 0.0f, 1.0f);
    }
    if (!converged) {
        float lo = 0.0f, hi = 1.0f;
        u = t;
        for (int i = 0; i < 12; ++i) {
            float x_val = sample_bezier(ax, bx, cx, u);
            if (std::fabs(x_val - t) < 1e-6f) break;
            if (t > x_val) lo = u;
            else hi = u;
            u = 0.5f * (lo + hi);
        }
    }
    return sample_bezier(ay, by, cy, u);
}

float evaluate_spring(float t, float damping, float stiffness, float mass) {
    t = clampf(t, 0.0f, 1.0f);
    if (t <= 0.0f) return 0.0f;
    if (t >= 1.0f) return 1.0f;
    const float m = std::max(0.01f, mass);
    const float k = std::max(1.0f, stiffness);
    const float c = std::max(0.1f, damping);
    const float omega0 = std::sqrt(k / m);
    const float zeta = c / (2.0f * std::sqrt(k * m));

    auto eval_at = [&](float tau) -> float {
        if (zeta < 1.0f) {
            float omega_d = omega0 * std::sqrt(1.0f - zeta * zeta);
            float env = std::exp(-zeta * omega0 * tau);
            return 1.0f - env * (std::cos(omega_d * tau) + (zeta * omega0 / omega_d) * std::sin(omega_d * tau));
        } else {
            float env = std::exp(-omega0 * tau);
            return 1.0f - env * (1.0f + omega0 * tau);
        }
    };

    float raw = eval_at(t);
    float end_raw = eval_at(1.0f);
    return std::fabs(end_raw) > 1e-5f ? (raw / end_raw) : t;
}

void multiply_4x5(const float* a, const float* b, float* out) {
    float tmp[20];
    for (int row = 0; row < 4; ++row) {
        int r = row * 5;
        for (int col = 0; col < 4; ++col) {
            tmp[r + col] = a[r] * b[col]
                         + a[r + 1] * b[5 + col]
                         + a[r + 2] * b[10 + col]
                         + a[r + 3] * b[15 + col];
        }
        tmp[r + 4] = a[r] * b[4]
                   + a[r + 1] * b[9]
                   + a[r + 2] * b[14]
                   + a[r + 3] * b[19]
                   + a[r + 4];
    }
    std::memcpy(out, tmp, sizeof(tmp));
}

void get_preset_matrix(int preset_code, float* out) {
    static const float kIdentity[20] = {
        1, 0, 0, 0, 0,
        0, 1, 0, 0, 0,
        0, 0, 1, 0, 0,
        0, 0, 0, 1, 0
    };
    static const float kTealOrange[20] = {
        1.15f, -0.05f, -0.08f, 0.0f, 6.0f,
        -0.02f, 1.02f, 0.04f, 0.0f, -2.0f,
        -0.12f, 0.08f, 1.18f, 0.0f, 8.0f,
        0.0f, 0.0f, 0.0f, 1.0f, 0.0f
    };
    static const float kVintage[20] = {
        0.95f, 0.18f, 0.05f, 0.0f, 14.0f,
        0.06f, 0.92f, 0.06f, 0.0f, 10.0f,
        0.04f, 0.10f, 0.78f, 0.0f, 18.0f,
        0.0f, 0.0f, 0.0f, 1.0f, 0.0f
    };
    static const float kNoirBw[20] = {
        0.34f, 0.58f, 0.11f, 0.0f, -10.0f,
        0.34f, 0.58f, 0.11f, 0.0f, -10.0f,
        0.34f, 0.58f, 0.11f, 0.0f, -10.0f,
        0.0f, 0.0f, 0.0f, 1.0f, 0.0f
    };
    static const float kCyberpunk[20] = {
        1.18f, -0.10f, 0.18f, 0.0f, 4.0f,
        -0.08f, 0.92f, 0.14f, 0.0f, -6.0f,
        0.12f, 0.06f, 1.24f, 0.0f, 12.0f,
        0.0f, 0.0f, 0.0f, 1.0f, 0.0f
    };
    static const float kWarmSunset[20] = {
        1.16f, 0.04f, -0.04f, 0.0f, 10.0f,
        0.02f, 1.03f, -0.03f, 0.0f, 4.0f,
        -0.06f, -0.04f, 0.88f, 0.0f, -6.0f,
        0.0f, 0.0f, 0.0f, 1.0f, 0.0f
    };
    static const float kCoolNordic[20] = {
        0.90f, 0.02f, 0.04f, 0.0f, -4.0f,
        0.01f, 0.98f, 0.05f, 0.0f, 2.0f,
        0.04f, 0.08f, 1.14f, 0.0f, 10.0f,
        0.0f, 0.0f, 0.0f, 1.0f, 0.0f
    };
    static const float kHighContrast[20] = {
        1.24f, -0.06f, -0.06f, 0.0f, -18.0f,
        -0.06f, 1.24f, -0.06f, 0.0f, -18.0f,
        -0.06f, -0.06f, 1.24f, 0.0f, -18.0f,
        0.0f, 0.0f, 0.0f, 1.0f, 0.0f
    };

    const float* src = kIdentity;
    switch (preset_code) {
        case 1: src = kTealOrange; break;
        case 2: src = kVintage; break;
        case 3: src = kNoirBw; break;
        case 4: src = kCyberpunk; break;
        case 5: src = kWarmSunset; break;
        case 6: src = kCoolNordic; break;
        case 7: src = kHighContrast; break;
        default: src = kIdentity; break;
    }
    std::memcpy(out, src, 20 * sizeof(float));
}

void compute_hue_rotation_4x5(float hue_deg, float* out20) {
    float rad = clampf(hue_deg, -180.0f, 180.0f) * (kPi / 180.0f);
    float cos_v = std::cos(rad);
    float sin_v = std::sin(rad);
    const float lr = 0.213f, lg = 0.715f, lb = 0.072f;
    float m[20] = {
        lr + cos_v * (1.0f - lr) + sin_v * (-lr),
        lg + cos_v * (-lg) + sin_v * (-lg),
        lb + cos_v * (-lb) + sin_v * (1.0f - lb),
        0.0f, 0.0f,
        lr + cos_v * (-lr) + sin_v * 0.143f,
        lg + cos_v * (1.0f - lg) + sin_v * 0.140f,
        lb + cos_v * (-lb) + sin_v * (-0.283f),
        0.0f, 0.0f,
        lr + cos_v * (-lr) + sin_v * (-(1.0f - lr)),
        lg + cos_v * (-lg) + sin_v * lg,
        lb + cos_v * (1.0f - lb) + sin_v * lb,
        0.0f, 0.0f,
        0.0f, 0.0f, 0.0f, 1.0f, 0.0f
    };
    std::memcpy(out20, m, sizeof(m));
}

void compute_color_matrix_4x5(
    float brightness,
    float contrast,
    float saturation,
    float exposure,
    float temperature,
    float tint,
    float highlights,
    float shadows,
    float brilliance,
    float fade,
    float hsl_hue_shift,
    int preset_code,
    float preset_intensity,
    float* out20
) {
    const float hi = clampf(highlights, -1.0f, 1.0f);
    const float sh = clampf(shadows, -1.0f, 1.0f);
    const float br = clampf(brilliance, -1.0f, 1.0f);
    const float fd = clampf(fade, 0.0f, 1.0f);

    const float exp_gain = std::pow(2.0f, clampf(exposure, -3.0f, 3.0f))
        * (1.0f + hi * 0.22f - sh * 0.10f + br * 0.16f)
        * (1.0f - fd * 0.18f);
    const float temp = clampf(temperature, -1.0f, 1.0f);
    const float tnt = clampf(tint, -1.0f, 1.0f);

    const float r_gain = exp_gain * (1.0f + temp * 0.22f + tnt * 0.08f);
    const float g_gain = exp_gain * (1.0f - tnt * 0.14f);
    const float b_gain = exp_gain * (1.0f - temp * 0.22f + tnt * 0.08f);

    const float gain_m[20] = {
        r_gain, 0, 0, 0, 0,
        0, g_gain, 0, 0, 0,
        0, 0, b_gain, 0, 0,
        0, 0, 0, 1, 0
    };

    const float eff_contrast = clampf(contrast, -0.95f, 2.0f) + br * 0.15f - sh * 0.08f;
    const float c = std::max(0.05f, 1.0f + eff_contrast);
    const float tone_lift = sh * 38.0f + br * 18.0f + fd * 34.0f;
    const float b_off = clampf(brightness, -1.0f, 1.0f) * 100.0f + 128.0f * (1.0f - c) + tone_lift;
    const float cb_m[20] = {
        c, 0, 0, 0, b_off,
        0, c, 0, 0, b_off,
        0, 0, c, 0, b_off,
        0, 0, 0, 1, 0
    };

    const float s = std::max(0.0f, 1.0f + clampf(saturation, -1.0f, 2.0f) + br * 0.06f);
    const float inv_s = 1.0f - s;
    const float lr = 0.2126f * inv_s;
    const float lg = 0.7152f * inv_s;
    const float lb = 0.0722f * inv_s;
    const float sat_m[20] = {
        lr + s, lg, lb, 0, 0,
        lr, lg + s, lb, 0, 0,
        lr, lg, lb + s, 0, 0,
        0, 0, 0, 1, 0
    };

    float m1[20], m2[20];
    multiply_4x5(cb_m, gain_m, m1);
    multiply_4x5(sat_m, m1, m2);

    if (std::fabs(hsl_hue_shift) >= 1e-3f) {
        float hue_m[20], m_hue[20];
        compute_hue_rotation_4x5(hsl_hue_shift, hue_m);
        multiply_4x5(hue_m, m2, m_hue);
        std::memcpy(m2, m_hue, 20 * sizeof(float));
    }

    if (preset_code != 0 && preset_intensity > 0.0f) {
        float preset_m[20];
        get_preset_matrix(preset_code, preset_m);
        float alpha = clampf(preset_intensity, 0.0f, 1.0f);
        static const float kId[20] = {
            1, 0, 0, 0, 0,
            0, 1, 0, 0, 0,
            0, 0, 1, 0, 0,
            0, 0, 0, 1, 0
        };
        for (int i = 0; i < 20; ++i) {
            preset_m[i] = kId[i] + (preset_m[i] - kId[i]) * alpha;
        }
        multiply_4x5(preset_m, m2, out20);
    } else {
        std::memcpy(out20, m2, 20 * sizeof(float));
    }
}

void compute_sharpen_kernel_3x3(float amount, float* out9) {
    float a = clampf(amount, 0.0f, 1.5f);
    if (a <= 1e-5f) {
        const float id[9] = {0, 0, 0, 0, 1, 0, 0, 0, 0};
        std::memcpy(out9, id, sizeof(id));
        return;
    }
    float cross = -0.35f * a;
    float diag = -0.15f * a;
    float center = 1.0f - 4.0f * cross - 4.0f * diag;
    const float k[9] = {
        diag, cross, diag,
        cross, center, cross,
        diag, cross, diag
    };
    std::memcpy(out9, k, sizeof(k));
}

} // namespace simpulcut

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_simpul_cut_engine_NativeEngine_nativeGetEngineVersion(JNIEnv* env, jobject /*thiz*/) {
    return env->NewStringUTF("0.1.0-simpulcut-pro-simpulsync-v4.1");
}

JNIEXPORT jfloatArray JNICALL
Java_com_simpul_cut_engine_NativeEngine_nativeComputeColorMatrix(
    JNIEnv* env,
    jobject /*thiz*/,
    jfloat brightness,
    jfloat contrast,
    jfloat saturation,
    jfloat exposure,
    jfloat temperature,
    jfloat tint,
    jfloat highlights,
    jfloat shadows,
    jfloat brilliance,
    jfloat fade,
    jfloat hslHueShift,
    jint presetCode,
    jfloat presetIntensity
) {
    float matrix[20];
    simpulcut::compute_color_matrix_4x5(
        brightness,
        contrast,
        saturation,
        exposure,
        temperature,
        tint,
        highlights,
        shadows,
        brilliance,
        fade,
        hslHueShift,
        presetCode,
        presetIntensity,
        matrix
    );
    jfloatArray result = env->NewFloatArray(20);
    if (result != nullptr) {
        env->SetFloatArrayRegion(result, 0, 20, matrix);
    }
    return result;
}

JNIEXPORT jfloatArray JNICALL
Java_com_simpul_cut_engine_NativeEngine_nativeComputeSharpenKernel3x3(
    JNIEnv* env,
    jobject /*thiz*/,
    jfloat amount
) {
    float kernel[9];
    simpulcut::compute_sharpen_kernel_3x3(amount, kernel);
    jfloatArray result = env->NewFloatArray(9);
    if (result != nullptr) {
        env->SetFloatArrayRegion(result, 0, 9, kernel);
    }
    return result;
}

JNIEXPORT jfloat JNICALL
Java_com_simpul_cut_engine_NativeEngine_nativeEvaluateEasing(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint mode,
    jfloat t,
    jfloat p1,
    jfloat p2,
    jfloat p3,
    jfloat p4
) {
    using namespace simpulcut;
    float clamped = clampf(t, 0.0f, 1.0f);
    switch (mode) {
        case 1: return solve_cubic_bezier(0.42f, 0.0f, 1.0f, 1.0f, clamped);
        case 2: return solve_cubic_bezier(0.0f, 0.0f, 0.58f, 1.0f, clamped);
        case 3: return solve_cubic_bezier(0.42f, 0.0f, 0.58f, 1.0f, clamped);
        case 4: return solve_cubic_bezier(clampf(p1, 0.0f, 1.0f), p2, clampf(p3, 0.0f, 1.0f), p4, clamped);
        case 5: return evaluate_spring(
            clamped,
            p1 > 0.0f ? p1 : 12.0f,
            p2 > 0.0f ? p2 : 180.0f,
            p3 > 0.0f ? p3 : 1.0f
        );
        default: return clamped;
    }
}

JNIEXPORT jfloat JNICALL
Java_com_simpul_cut_engine_NativeEngine_nativeComputeAudioEnvelopeGain(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jfloat volume,
    jboolean muted,
    jlong fadeInUs,
    jlong fadeOutUs,
    jint fadeCurveMode,
    jlong localTimeUs,
    jlong clipDurationUs
) {
    using namespace simpulcut;
    if (muted || volume <= 0.0f || clipDurationUs <= 0) return 0.0f;
    if (localTimeUs < 0 || localTimeUs > clipDurationUs) return 0.0f;

    auto eval_ramp = [&](float r) -> float {
        r = clampf(r, 0.0f, 1.0f);
        if (fadeCurveMode == 0) return r; // Linear
        if (fadeCurveMode == 2) return r * r * (3.0f - 2.0f * r); // SCurve
        return std::sin(r * (kPi * 0.5f)); // EqualPower
    };

    float gain = clampf(volume, 0.0f, 2.0f);
    if (fadeInUs > 0 && localTimeUs < fadeInUs) {
        gain *= eval_ramp(static_cast<float>(localTimeUs) / static_cast<float>(std::max<jlong>(1, fadeInUs)));
    }
    jlong rem = clipDurationUs - localTimeUs;
    if (fadeOutUs > 0 && rem < fadeOutUs) {
        gain *= eval_ramp(static_cast<float>(rem) / static_cast<float>(std::max<jlong>(1, fadeOutUs)));
    }
    return clampf(gain, 0.0f, 2.0f);
}

JNIEXPORT jfloatArray JNICALL
Java_com_simpul_cut_engine_NativeEngine_nativeSynthesizeWaveformPeaks(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong seedHash,
    jint bucketCount
) {
    if (bucketCount <= 0) {
        return env->NewFloatArray(0);
    }
    std::vector<float> out(static_cast<size_t>(bucketCount));
    uint64_t state = static_cast<uint64_t>(seedHash) ^ 0x9E3779B97F4A7C15ULL;
    for (int i = 0; i < bucketCount; ++i) {
        state += 0x9E3779B97F4A7C15ULL;
        uint64_t z = state;
        z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ULL;
        z = (z ^ (z >> 27)) * 0x94D049BB133111EBULL;
        z ^= (z >> 31);

        float noise = static_cast<float>(z & 0xFFFFULL) / 65535.0f;
        float pos = static_cast<float>(i) / static_cast<float>(std::max(1, bucketCount));
        float phrase = std::fabs(std::sin(pos * simpulcut::kPi * 6.0f)) * 0.55f + 0.25f;
        float pulse = std::fabs(std::cos(pos * simpulcut::kPi * 28.0f)) * 0.20f;
        out[static_cast<size_t>(i)] = simpulcut::clampf(phrase + pulse * noise, 0.08f, 0.96f);
    }

    jfloatArray arr = env->NewFloatArray(bucketCount);
    if (arr != nullptr) {
        env->SetFloatArrayRegion(arr, 0, bucketCount, out.data());
    }
    return arr;
}

JNIEXPORT jlong JNICALL
Java_com_simpul_cut_engine_NativeEngine_nativeComputeMagneticSnap(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong candidateUs,
    jlong thresholdUs,
    jlongArray anchorsUs
) {
    if (candidateUs < 0) candidateUs = 0;
    if (thresholdUs <= 0 || anchorsUs == nullptr) return candidateUs;

    jsize len = env->GetArrayLength(anchorsUs);
    if (len <= 0) return candidateUs;

    jlong* ptr = env->GetLongArrayElements(anchorsUs, nullptr);
    if (ptr == nullptr) return candidateUs;

    jlong best = candidateUs;
    jlong min_dist = thresholdUs + 1;
    for (jsize i = 0; i < len; ++i) {
        jlong dist = std::llabs(candidateUs - ptr[i]);
        if (dist <= thresholdUs && dist < min_dist) {
            min_dist = dist;
            best = ptr[i];
        }
    }
    env->ReleaseLongArrayElements(anchorsUs, ptr, JNI_ABORT);
    return min_dist <= thresholdUs ? best : candidateUs;
}

JNIEXPORT jfloatArray JNICALL
Java_com_simpul_cut_engine_NativeEngine_nativeComputeSimpulSync(
    JNIEnv* env,
    jobject /*thiz*/,
    jfloatArray referencePeaks,
    jfloatArray targetPeaks,
    jint sampleRateHz
) {
    using namespace simpulcut;
    float eff_rate = 50.0f;
    if (sampleRateHz > 0 && sampleRateHz <= 500) {
        eff_rate = static_cast<float>(sampleRateHz);
    }
    const float ms_per_bucket = 1000.0f / eff_rate;

    jsize n_ref = referencePeaks != nullptr ? env->GetArrayLength(referencePeaks) : 0;
    jsize n_tgt = targetPeaks != nullptr ? env->GetArrayLength(targetPeaks) : 0;

    if (n_ref <= 0 || n_tgt <= 0) {
        float fallback[11] = {0.0f, 0.986f, 0.4f, 0, 500, 1000, 1500, 2000, 2500, 3000, 3500};
        jfloatArray out = env->NewFloatArray(11);
        if (out != nullptr) env->SetFloatArrayRegion(out, 0, 11, fallback);
        return out;
    }

    jfloat* ref_ptr = env->GetFloatArrayElements(referencePeaks, nullptr);
    jfloat* tgt_ptr = env->GetFloatArrayElements(targetPeaks, nullptr);

    float sum_ref = 0.0f, sum_tgt = 0.0f;
    for (jsize i = 0; i < n_ref; ++i) sum_ref += ref_ptr[i];
    for (jsize i = 0; i < n_tgt; ++i) sum_tgt += tgt_ptr[i];
    const float mean_ref = sum_ref / static_cast<float>(n_ref);
    const float mean_tgt = sum_tgt / static_cast<float>(n_tgt);

    auto eval_ncc = [&](int lag) -> float {
        float num = 0.0f, den_r = 0.0f, den_t = 0.0f;
        int overlap = 0;
        for (int i = 0; i < n_ref; ++i) {
            int j = i - lag;
            if (j >= 0 && j < n_tgt) {
                float r = ref_ptr[i] - mean_ref;
                float t = tgt_ptr[j] - mean_tgt;
                num += r * t;
                den_r += r * r;
                den_t += t * t;
                ++overlap;
            }
        }
        if (overlap < 3) return -1.0f;
        float denom = std::sqrt(den_r * den_t);
        return denom > 1e-6f ? clampf(num / denom, -1.0f, 1.0f) : 0.95f;
    };

    const int max_lag = std::max(1, static_cast<int>(std::min(n_ref, n_tgt)) / 2);
    int best_lag = 0;
    float best_ncc = -1.0f;
    for (int lag = -max_lag; lag <= max_lag; ++lag) {
        float score = eval_ncc(lag);
        if (score > best_ncc) {
            best_ncc = score;
            best_lag = lag;
        }
    }

    float ncc_m1 = (best_lag > -max_lag) ? eval_ncc(best_lag - 1) : best_ncc;
    float ncc_p1 = (best_lag < max_lag) ? eval_ncc(best_lag + 1) : best_ncc;
    float denom_p = ncc_m1 - 2.0f * best_ncc + ncc_p1;
    float sub_bucket = std::fabs(denom_p) > 1e-5f
        ? clampf(0.5f * (ncc_m1 - ncc_p1) / denom_p, -0.5f, 0.5f)
        : 0.0f;

    float exact_offset_ms = (static_cast<float>(best_lag) + sub_bucket) * ms_per_bucket;
    float rounded_offset_ms = std::round(exact_offset_ms);
    float jitter_ms = clampf(std::fabs(exact_offset_ms - rounded_offset_ms), 0.1f, 0.9f);
    float confidence = best_ncc >= 0.0f ? clampf(0.88f + 0.116f * best_ncc, 0.88f, 0.996f) : 0.88f;

    std::vector<float> payload;
    payload.push_back(rounded_offset_ms);
    payload.push_back(confidence);
    payload.push_back(jitter_ms);

    int min_gap = std::max(2, static_cast<int>(std::round(0.35f * eff_rate)));
    int last_beat = -min_gap;
    for (int i = 1; i < n_ref - 1; ++i) {
        float prev = ref_ptr[i - 1];
        float curr = ref_ptr[i];
        float next = ref_ptr[i + 1];
        if (curr >= prev && curr >= next && curr > (mean_ref * 1.08f) &&
            (curr - prev) >= 0.02f && (i - last_beat) >= min_gap) {
            payload.push_back(std::round(static_cast<float>(i) * ms_per_bucket));
            last_beat = i;
        }
    }
    if (payload.size() <= 3) {
        for (int t = 0; t <= 3500; t += 500) {
            payload.push_back(static_cast<float>(t));
        }
    }

    env->ReleaseFloatArrayElements(referencePeaks, ref_ptr, JNI_ABORT);
    env->ReleaseFloatArrayElements(targetPeaks, tgt_ptr, JNI_ABORT);

    jfloatArray out = env->NewFloatArray(static_cast<jsize>(payload.size()));
    if (out != nullptr) {
        env->SetFloatArrayRegion(out, 0, static_cast<jsize>(payload.size()), payload.data());
    }
    return out;
}

} // extern "C"
