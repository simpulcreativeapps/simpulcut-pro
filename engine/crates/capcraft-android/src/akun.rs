// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

//! Bagian sandi untuk dua layanan Simpul yang dipanggil aplikasi:
//!
//! - **Simpul Akun** (masuk dengan Google, tanpa kata sandi). Setiap permintaan
//!   ditandatangani kunci pemasangan ([`akun_sign`]) dan setiap jawaban wajib bertanda
//!   tangan server ([`akun_verify_reply`]). Protokolnya di repo `simpul-akun`.
//! - **Simpul Manifest** (pembaruan aplikasi). `manifest.json` hanya boleh dibaca setelah
//!   tanda tangan Ed25519-nya cocok dengan salah satu kunci tepercaya
//!   ([`update_verify_manifest`]), sama seperti `simpul-guard`.
//!
//! Pengiriman HTTP dilakukan aplikasi (Kotlin). Yang ditanam di sini hanya kunci **publik**.

use base64::Engine;
use ed25519_dalek::{Signature, Signer, VerifyingKey};
use serde::Deserialize;
use sha2::{Digest, Sha256};

use crate::MobileError;
use crate::report::ReportHeaders;

/// Alamat layanan akun. Aplikasi hanya memanggil alamat ini.
pub const AKUN_BASE_URL: &str = "https://simpul-akun.simpul-lapor.workers.dev";
/// Kunci publik Ed25519 server akun (bukan rahasia).
const AKUN_SERVER_KEY_B64: &str = "sIp4wesBmmLXzMlaOoMeLnZt4WHneCqlV3VeXPDdpdM=";

/// Kunci publik tepercaya untuk `manifest.json.sig` (sama dengan `simpul-guard/src/keys.rs`).
const MANIFEST_KEYS: [(&str, &str); 2] = [
    // utama
    ("f2559a7d4050782e", "MwVg/bB4PvAdFRZXGU6tYBeDlyxVOQCebquisopk1pQ="),
    // cadangan (offline)
    ("dbe26ff02233cfbc", "EvEXi9kYkOG2Rn9c0TItlp/12ernpJz4TC+kHbiaU2E="),
];
const MAX_MANIFEST_BYTES: usize = 256 * 1024;

fn b64() -> base64::engine::GeneralPurpose {
    base64::engine::general_purpose::STANDARD
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn failed(message: &str) -> MobileError {
    MobileError::Failed(message.to_string())
}

fn verifying_key(b64_key: &str) -> Option<VerifyingKey> {
    let bytes: [u8; 32] = b64().decode(b64_key).ok()?.try_into().ok()?;
    VerifyingKey::from_bytes(&bytes).ok()
}

fn verify(key_b64: &str, message: &[u8], signature_b64: &str) -> bool {
    let Some(key) = verifying_key(key_b64) else { return false };
    let Some(sig) = b64()
        .decode(signature_b64.trim())
        .ok()
        .and_then(|s| <[u8; 64]>::try_from(s).ok())
    else {
        return false;
    };
    key.verify_strict(message, &Signature::from_bytes(&sig)).is_ok()
}

// ---------------------------------------------------------------- Simpul Akun

/// Header `x-simpul-key` dan `x-simpul-sig` untuk `POST <path>` ke Simpul Akun.
/// `time` = detik Unix yang juga dikirim sebagai `x-simpul-time`; `body` = isi persis.
#[uniffi::export]
pub fn akun_sign(seed: Vec<u8>, path: String, time: u64, body: String) -> Result<ReportHeaders, MobileError> {
    if !path.starts_with("/v1/") || path.contains(['\n', '\r']) {
        return Err(failed("Jalur layanan akun tidak sah."));
    }
    let seed: [u8; 32] = seed.as_slice().try_into().map_err(|_| failed("Kunci pemasangan rusak."))?;
    let key = ed25519_dalek::SigningKey::from_bytes(&seed);
    let message = format!("simpul-akun-v1\n{path}\n{time}\n{}", hex(&Sha256::digest(body.as_bytes())));
    Ok(ReportHeaders {
        key_b64: b64().encode(key.verifying_key().to_bytes()),
        signature_b64: b64().encode(key.sign(message.as_bytes()).to_bytes()),
    })
}

/// `true` bila jawaban Simpul Akun bertanda tangan server yang sah. Jawaban galat yang
/// dibuat sebelum permintaan diperiksa memakai konteks `-`, jadi keduanya dicoba.
#[uniffi::export]
pub fn akun_verify_reply(path: String, time: u64, status: u16, body: String, signature_b64: String) -> bool {
    let with_context = format!("simpul-akun-response-v1\n{path}|{time}\n{status}\n{body}");
    let without = format!("simpul-akun-response-v1\n-\n{status}\n{body}");
    verify(AKUN_SERVER_KEY_B64, with_context.as_bytes(), &signature_b64)
        || verify(AKUN_SERVER_KEY_B64, without.as_bytes(), &signature_b64)
}

// ---------------------------------------------------------------- Simpul Manifest

#[derive(Deserialize)]
struct SigFile {
    alg: String,
    key_id: String,
    sig: String,
}

/// `true` bila `body` (isi persis `manifest.json`) ditandatangani salah satu kunci tepercaya
/// menurut `sig` (isi `manifest.json.sig`). Manifest yang gagal di sini tidak boleh dibaca.
#[uniffi::export]
pub fn update_verify_manifest(body: Vec<u8>, sig: Vec<u8>) -> bool {
    if body.is_empty() || body.len() > MAX_MANIFEST_BYTES || sig.len() > 4096 {
        return false;
    }
    let Ok(file) = serde_json::from_slice::<SigFile>(&sig) else { return false };
    if file.alg != "ed25519" {
        return false;
    }
    MANIFEST_KEYS
        .iter()
        .find(|(id, _)| *id == file.key_id)
        .is_some_and(|(_, key)| verify(key, &body, &file.sig))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn akun_signature_matches_server_format() {
        let seed = [7u8; 32];
        let h = akun_sign(seed.to_vec(), "/v1/login/start".into(), 1_800_000_000, "{}".into()).unwrap();
        let key = ed25519_dalek::SigningKey::from_bytes(&seed);
        let msg = format!("simpul-akun-v1\n/v1/login/start\n1800000000\n{}", hex(&Sha256::digest(b"{}")));
        assert!(verify(&b64().encode(key.verifying_key().to_bytes()), msg.as_bytes(), &h.signature_b64));
        assert_eq!(h.key_b64, b64().encode(key.verifying_key().to_bytes()));
    }

    #[test]
    fn akun_rejects_bad_path_and_seed() {
        assert!(akun_sign(vec![1; 32], "/auth/google".into(), 1, "".into()).is_err());
        assert!(akun_sign(vec![1; 31], "/v1/me".into(), 1, "".into()).is_err());
    }

    #[test]
    fn akun_reply_without_signature_is_rejected() {
        assert!(!akun_verify_reply("/v1/me".into(), 1, 200, "{}".into(), "".into()));
        assert!(!akun_verify_reply("/v1/me".into(), 1, 200, "{}".into(), b64().encode([0u8; 64])));
    }

    #[test]
    fn production_manifest_signature_verifies() {
        // Salinan persis manifest produksi (simpul-guard tests/fixtures/production.json).
        let body = include_bytes!("../testdata/production.json");
        let sig = include_bytes!("../testdata/production.json.sig");
        assert!(update_verify_manifest(body.to_vec(), sig.to_vec()));
        let mut tampered = body.to_vec();
        tampered[10] ^= 1;
        assert!(!update_verify_manifest(tampered, sig.to_vec()));
    }

    #[test]
    fn manifest_with_unknown_key_is_rejected() {
        let sig = br#"{"alg":"ed25519","key_id":"289a942fc13eb4a1","sig":"AAAA"}"#;
        assert!(!update_verify_manifest(b"{}".to_vec(), sig.to_vec()));
        assert!(!update_verify_manifest(Vec::new(), Vec::new()));
    }
}
