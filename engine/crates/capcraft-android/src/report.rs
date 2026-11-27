// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

//! Laporan bug dan usulan fitur ke Simpul Lapor (protokol v2), bagian sandinya.
//!
//! Protokol (lihat repo `simpul-lapor`):
//!   1. `POST /v2/challenge` dengan header `x-simpul-nonce` ([`report_new_nonce`]).
//!      Jawaban wajib bertanda tangan server ([`report_verify_reply`], konteks = nonce),
//!      lalu dibaca dengan [`report_read_challenge`].
//!   2. Bukti kerja atas tantangan ([`report_solve_pow`]).
//!   3. Isi laporan ([`report_bug_body`] / [`report_feature_body`]) ditandatangani kunci
//!      pemasangan ([`report_sign`]) dan dikirim ke `POST /v2/report`. Jawabannya juga
//!      wajib bertanda tangan (konteks = tantangan), lalu dibaca [`report_read_result`].
//!
//! Pengiriman HTTP dilakukan aplikasi (Kotlin), karena resolusi DNS dari kode native
//! tidak andal di sebagian ponsel. Semua keputusan keamanan ada di sini.
//!
//! Yang ditanam hanya kunci **publik** server. Kunci pemasangan dibuat acak di ponsel
//! ([`report_new_install_seed`]), tidak memuat identitas apa pun, dan disimpan aplikasi
//! terenkripsi (AndroidKeyStore).

use base64::Engine;
use ed25519_dalek::{Signer, SigningKey, VerifyingKey};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};

use crate::MobileError;

/// Alamat penerima. Aplikasi mengirim ke sini, bukan ke alamat lain.
pub const REPORT_BASE_URL: &str = "https://simpul-lapor.simpul-lapor.workers.dev";
/// Kunci publik Ed25519 penerima (bukan rahasia).
const SERVER_KEY_B64: &str = "9b37rE52vJMf0fhN9pxlnT7xJxfL1NLNXbWCrQ8i2/Q=";
/// Nama aplikasi di penerima.
pub const REPORT_APP_ID: &str = "cut";
/// Batas atas bukti kerja yang mau dikerjakan ponsel (2^24 hash, beberapa detik).
const MAX_POW_BITS: u32 = 24;

const MAX_DESCRIPTION: usize = 2000;
const MAX_LOG: usize = 8000;
const MAX_FEATURE_TITLE: usize = 100;
const FEATURE_CATEGORIES: [&str; 6] =
    ["ai_tools", "video_editing", "audio_music", "export_formats", "ui_themes", "other"];

fn b64() -> base64::engine::GeneralPurpose {
    base64::engine::general_purpose::STANDARD
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn failed(message: &str) -> MobileError {
    MobileError::Failed(message.to_string())
}

fn random_bytes<const N: usize>() -> Result<[u8; N], MobileError> {
    let mut buf = [0u8; N];
    getrandom::fill(&mut buf).map_err(|_| failed("Sumber acak sistem tidak tersedia."))?;
    Ok(buf)
}

fn signing_key(seed: &[u8]) -> Result<SigningKey, MobileError> {
    let seed: [u8; 32] = seed.try_into().map_err(|_| failed("Kunci pemasangan rusak."))?;
    Ok(SigningKey::from_bytes(&seed))
}

/// Tantangan dari penerima.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ReportChallenge {
    pub challenge: String,
    pub bits: u32,
}

/// Header yang dikirim bersama `POST /v2/report`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ReportHeaders {
    /// `x-simpul-key`: kunci publik pemasangan (base64).
    pub key_b64: String,
    /// `x-simpul-sig`: tanda tangan atas tantangan + bukti kerja + sha256 isi (base64).
    pub signature_b64: String,
}

/// Kunci pemasangan baru: 32 byte acak. Simpan terenkripsi dan pakai ulang untuk semua
/// laporan dari pemasangan ini (penerima membatasi jumlah kiriman per kunci).
#[uniffi::export]
pub fn report_new_install_seed() -> Result<Vec<u8>, MobileError> {
    Ok(random_bytes::<32>()?.to_vec())
}

/// Nilai header `x-simpul-nonce`: 32 heksadesimal acak, baru untuk setiap tantangan.
#[uniffi::export]
pub fn report_new_nonce() -> Result<String, MobileError> {
    Ok(hex(&random_bytes::<16>()?))
}

/// Apakah jawaban penerima bertanda tangan sah. `context` adalah nonce (untuk
/// `/v2/challenge`) atau tantangan (untuk `/v2/report`); `signature_b64` dari header
/// `x-simpul-server-sig`. Jawaban yang gagal di sini harus dibuang.
#[uniffi::export]
pub fn report_verify_reply(context: String, status: u16, body: String, signature_b64: String) -> bool {
    verify_reply_with(SERVER_KEY_B64, &context, status, &body, &signature_b64)
}

fn verify_reply_with(key_b64: &str, context: &str, status: u16, body: &str, signature_b64: &str) -> bool {
    let Some(key) = b64().decode(key_b64).ok().and_then(|k| <[u8; 32]>::try_from(k).ok()) else {
        return false;
    };
    let Some(sig) = b64().decode(signature_b64.trim()).ok().and_then(|s| <[u8; 64]>::try_from(s).ok()) else {
        return false;
    };
    let Ok(key) = VerifyingKey::from_bytes(&key) else {
        return false;
    };
    let message = format!("simpul-response-v2\n{context}\n{status}\n{body}");
    key.verify_strict(message.as_bytes(), &ed25519_dalek::Signature::from_bytes(&sig)).is_ok()
}

/// Baca jawaban `/v2/challenge` yang **sudah** lolos [`report_verify_reply`].
#[uniffi::export]
pub fn report_read_challenge(status: u16, body: String) -> Result<ReportChallenge, MobileError> {
    let value: Value = serde_json::from_str(&body).unwrap_or_default();
    if status != 200 {
        return Err(reply_error(status, &value));
    }
    let challenge = value
        .get("challenge")
        .and_then(Value::as_str)
        .filter(|c| !c.is_empty() && c.len() <= 512)
        .ok_or_else(|| failed("Penerima tidak memberi tantangan."))?
        .to_string();
    let bits = value.get("bits").and_then(Value::as_u64).unwrap_or(0);
    let bits = u32::try_from(bits).map_err(|_| failed("Penerima meminta bukti kerja yang tidak wajar."))?;
    Ok(ReportChallenge { challenge, bits })
}

fn leading_zero_bits(bytes: &[u8]) -> u32 {
    let mut bits = 0;
    for b in bytes {
        if *b == 0 {
            bits += 8;
        } else {
            bits += b.leading_zeros();
            break;
        }
    }
    bits
}

/// Bukti kerja: angka `pow` sehingga `sha256("<tantangan>:<pow>")` diawali `bits` bit nol.
/// Jalankan di thread latar; 20 bit butuh sekitar sejuta hash.
#[uniffi::export]
pub fn report_solve_pow(challenge: String, bits: u32) -> Result<String, MobileError> {
    if bits > MAX_POW_BITS {
        return Err(failed("Penerima meminta bukti kerja yang tidak wajar."));
    }
    for nonce in 0u64..(1u64 << (MAX_POW_BITS + 6)) {
        let digest = Sha256::digest(format!("{challenge}:{nonce}").as_bytes());
        if leading_zero_bits(&digest) >= bits {
            return Ok(nonce.to_string());
        }
    }
    Err(failed("Bukti kerja tidak selesai."))
}

fn trimmed(text: &str, max: usize) -> String {
    text.trim().chars().take(max).collect()
}

/// Isi laporan bug. `log` hanya diisi bila pengguna mengizinkan; tiap barisnya harus
/// berbentuk log aplikasi Simpul (`<detik-unix> v<versi> <kejadian>`).
#[uniffi::export]
pub fn report_bug_body(version: String, os: String, description: String, log: Option<String>) -> Result<String, MobileError> {
    let description = trimmed(&description, MAX_DESCRIPTION);
    if description.chars().count() < 5 {
        return Err(failed("Ceritakan masalahnya sedikit lebih panjang."));
    }
    let mut payload = json!({
        "app": REPORT_APP_ID,
        "version": trimmed(&version, 32),
        "os": trimmed(&os, 60),
        "kind": "bug",
        "description": description,
    });
    if let Some(log) = log.filter(|l| !l.trim().is_empty()) {
        let lines: Vec<String> = log.lines().take(80).map(|l| l.chars().take(300).collect()).collect();
        payload["log"] = Value::String(trimmed(&lines.join("\n"), MAX_LOG));
    }
    Ok(payload.to_string())
}

/// Isi usulan fitur. Sengaja tanpa kontak, log, atau pengenal perangkat: penerima
/// menjanjikan "tanpa nama, email, atau alamat IP".
#[uniffi::export]
pub fn report_feature_body(
    version: String,
    os: String,
    title: String,
    category: String,
    description: String,
) -> Result<String, MobileError> {
    let title = trimmed(&title.replace(['\r', '\n'], " "), MAX_FEATURE_TITLE);
    let description = trimmed(&description, MAX_DESCRIPTION);
    if title.chars().count() < 3 {
        return Err(failed("Judul usulan terlalu pendek."));
    }
    if description.chars().count() < 8 {
        return Err(failed("Penjelasan usulan terlalu pendek."));
    }
    let category = if FEATURE_CATEGORIES.contains(&category.as_str()) { category } else { "other".to_string() };
    Ok(json!({
        "app": REPORT_APP_ID,
        "version": trimmed(&version, 32),
        "os": trimmed(&os, 60),
        "kind": "feature",
        "title": title,
        "category": category,
        "description": description,
    })
    .to_string())
}

/// Tanda tangani laporan. `body` harus dikirim **persis** sama (byte demi byte).
#[uniffi::export]
pub fn report_sign(seed: Vec<u8>, challenge: String, pow: String, body: String) -> Result<ReportHeaders, MobileError> {
    let key = signing_key(&seed)?;
    let message = format!("simpul-report-v2\n{challenge}\n{pow}\n{}", hex(&Sha256::digest(body.as_bytes())));
    Ok(ReportHeaders {
        key_b64: b64().encode(key.verifying_key().to_bytes()),
        signature_b64: b64().encode(key.sign(message.as_bytes()).to_bytes()),
    })
}

/// Baca jawaban `/v2/report` yang **sudah** lolos [`report_verify_reply`]. Mengembalikan
/// nomor laporan; kalau ditolak, pesan dari penerima.
#[uniffi::export]
pub fn report_read_result(status: u16, body: String) -> Result<u64, MobileError> {
    let value: Value = serde_json::from_str(&body).unwrap_or_default();
    if status == 200 && value.get("ok").and_then(Value::as_bool) == Some(true) {
        Ok(value.get("id").and_then(Value::as_u64).unwrap_or(0))
    } else {
        Err(reply_error(status, &value))
    }
}

fn reply_error(status: u16, value: &Value) -> MobileError {
    let message = value
        .get("error")
        .and_then(Value::as_str)
        .map(|e| e.chars().take(200).collect::<String>())
        .unwrap_or_else(|| format!("Penerima menjawab {status}."));
    MobileError::Failed(message)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn server_key() -> SigningKey {
        SigningKey::from_bytes(&[7u8; 32])
    }

    fn server_sign(context: &str, status: u16, body: &str) -> String {
        let message = format!("simpul-response-v2\n{context}\n{status}\n{body}");
        b64().encode(server_key().sign(message.as_bytes()).to_bytes())
    }

    #[test]
    fn reply_signature_is_checked_strictly() {
        let key = b64().encode(server_key().verifying_key().to_bytes());
        let sig = server_sign("abc", 200, "{\"ok\":true}");
        assert!(verify_reply_with(&key, "abc", 200, "{\"ok\":true}", &sig));
        assert!(!verify_reply_with(&key, "abc", 200, "{\"ok\":false}", &sig), "isi diubah");
        assert!(!verify_reply_with(&key, "lain", 200, "{\"ok\":true}", &sig), "konteks lain");
        assert!(!verify_reply_with(&key, "abc", 201, "{\"ok\":true}", &sig), "status lain");
        assert!(!verify_reply_with(&key, "abc", 200, "{\"ok\":true}", "bukan-base64"));
        // Kunci produksi yang ditanam tidak menerima tanda tangan kunci uji.
        assert!(!report_verify_reply("abc".into(), 200, "{\"ok\":true}".into(), sig));
    }

    #[test]
    fn pow_meets_bits_and_refuses_unreasonable_requests() {
        let pow = report_solve_pow("tantangan".into(), 12).unwrap();
        let digest = Sha256::digest(format!("tantangan:{pow}").as_bytes());
        assert!(leading_zero_bits(&digest) >= 12);
        assert!(report_solve_pow("x".into(), MAX_POW_BITS + 1).is_err());
    }

    #[test]
    fn signature_matches_the_server_check() {
        let seed = report_new_install_seed().unwrap();
        let body = report_feature_body("0.1.7-beta".into(), "android 36".into(), "Judul usulan".into(), "ai_tools".into(), "Penjelasan yang cukup".into()).unwrap();
        let h = report_sign(seed.clone(), "c".into(), "42".into(), body.clone()).unwrap();
        let key = VerifyingKey::from_bytes(&b64().decode(&h.key_b64).unwrap().try_into().unwrap()).unwrap();
        let sig = ed25519_dalek::Signature::from_bytes(&b64().decode(&h.signature_b64).unwrap().try_into().unwrap());
        let message = format!("simpul-report-v2\nc\n42\n{}", hex(&Sha256::digest(body.as_bytes())));
        assert!(key.verify_strict(message.as_bytes(), &sig).is_ok());
        // Kunci yang sama untuk seed yang sama.
        assert_eq!(report_sign(seed, "d".into(), "1".into(), body).unwrap().key_b64, h.key_b64);
        assert!(report_sign(vec![1, 2, 3], "c".into(), "1".into(), String::new()).is_err());
    }

    #[test]
    fn feature_body_has_no_contact_and_unknown_category_becomes_other() {
        let body = report_feature_body("0.1.7".into(), "android".into(), "Judul\nbaru".into(), "rahasia".into(), "Penjelasan cukup panjang".into()).unwrap();
        let v: Value = serde_json::from_str(&body).unwrap();
        assert_eq!(v["kind"], "feature");
        assert_eq!(v["app"], "cut");
        assert_eq!(v["category"], "other");
        assert_eq!(v["title"], "Judul baru");
        let keys: Vec<&String> = v.as_object().unwrap().keys().collect();
        assert_eq!(keys.len(), 7, "hanya app, version, os, kind, title, category, description");
        assert!(report_feature_body("1".into(), "a".into(), "ab".into(), "other".into(), "cukup panjang".into()).is_err());
        assert!(report_feature_body("1".into(), "a".into(), "Judul".into(), "other".into(), "pendek".into()).is_err());
    }

    #[test]
    fn replies_are_read_with_server_messages() {
        let c = report_read_challenge(200, "{\"ok\":true,\"challenge\":\"abc\",\"bits\":20}".into()).unwrap();
        assert_eq!(c, ReportChallenge { challenge: "abc".into(), bits: 20 });
        assert!(report_read_challenge(429, "{\"error\":\"Terlalu banyak\"}".into()).unwrap_err().to_string().contains("Terlalu banyak"));
        assert_eq!(report_read_result(200, "{\"ok\":true,\"id\":12}".into()).unwrap(), 12);
        assert!(report_read_result(400, "tidak json".into()).is_err());
    }

    #[test]
    fn bug_body_keeps_log_shape() {
        let body = report_bug_body("0.1.7".into(), "android".into(), "Aplikasi tertutup sendiri".into(), Some("1795768000 v0.1.7 ekspor gagal".into())).unwrap();
        let v: Value = serde_json::from_str(&body).unwrap();
        assert_eq!(v["kind"], "bug");
        assert_eq!(v["log"], "1795768000 v0.1.7 ekspor gagal");
        assert!(report_bug_body("1".into(), "a".into(), "hm".into(), None).is_err());
    }
}
