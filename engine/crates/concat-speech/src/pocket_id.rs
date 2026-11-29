//! "Your voice" in Indonesian: Pocket TTS Indonesian (anak10thn's fine-tune
//! of Kyutai's Pocket TTS, CC-BY-4.0), read in the voice of a short
//! recording.
//!
//! The files are the public bundle exactly as published (pinned by revision
//! and digest below) - nothing is re-exported or hosted by us. sherpa-onnx's
//! Pocket path cannot take them as they are (their KV caches are FLOAT16,
//! the voice wants a BOS frame before it, and the tokenizer is a
//! SentencePiece `.model`), so this is the whole pipeline on ONNX Runtime,
//! after the MIT-licensed PocketTTS.cpp:
//!
//! 1. the recording (24 kHz mono, at most 30 s) through the Mimi encoder,
//!    with the bundle's BOS frame in front of it;
//! 2. per sentence: the voice, then the text, conditioned into the main
//!    transformer; then one latent frame at a time, each from one step of
//!    the flow network, until the end-of-speech logit says stop;
//! 3. the latents through the Mimi decoder, in chunks, to 24 kHz audio.
//!
//! The pure parts (tokenizer, text preparation, the `.npy` reader) are
//! tested here; the networks only ever run on the phone.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};

use crate::DownloadProgress;

/// The bundle's id in the speech models folder and the settings list.
pub const BUNDLE_ID: &str = "pocket-tts-indonesian-6l-2026-09-10";

/// The voice that reads in the user's own recording.
pub const CLONE_VOICE: i32 = 1199;

/// What the bundle speaks at.
pub const SAMPLE_RATE: u32 = 24_000;

/// The repository revision every file is pinned to.
const REVISION: &str = "382fe85ca848546efb04bf1b7fdba78c6396e2ce";

/// One file of the bundle.
pub struct BundleFile {
    /// Its name in the repository's `onnx/` folder, and on disk.
    pub name: &'static str,
    /// Exact size in bytes.
    pub bytes: u64,
    /// SHA-256 of the file, as the repository's LFS records it.
    pub sha256: &'static str,
}

/// The files, as published (CC-BY-4.0).
pub const FILES: &[BundleFile] = &[
    BundleFile { name: "text_conditioner.onnx", bytes: 16_388_310, sha256: "f3927e4c01994d1aaad306820aead1033cabc30bb3ac43469ff9919a3d2006e7" },
    BundleFile { name: "flow_lm_main_int8.onnx", bytes: 75_865_936, sha256: "dba97a71fdb9f099165298f930936d170a42d14967d1fb0ab6853a84a7fef026" },
    BundleFile { name: "flow_lm_flow_int8.onnx", bytes: 9_935_594, sha256: "5160e2a82d0ce3839c048b3da413ab8c2fa330202a7dd00b55fe81934b8e0791" },
    BundleFile { name: "mimi_encoder.onnx", bytes: 39_259_746, sha256: "ec1ec959af10d161776a4385043448409e371312ceed5d7ff2ee7e47c24b766a" },
    BundleFile { name: "mimi_decoder_int8.onnx", bytes: 22_616_918, sha256: "a05a81992037d3322e8945c3c7884e7a1f31b31932bdb550e5ee2861f2a6f79d" },
    BundleFile { name: "tokenizer.model", bytes: 311_347, sha256: "3ae0af2658bf8f54c6720603b4d965cad97d67cb0f245636d0eb23ff4f865fd8" },
    BundleFile { name: "bos_before_voice.npy", bytes: 4_224, sha256: "2c52fe74873052f8daa1d0e6ff079c474b184ec2165c20cc4e5bca41ff9bbf0c" },
];

/// The whole download.
pub const BUNDLE_BYTES: u64 = 16_388_310 + 75_865_936 + 9_935_594 + 39_259_746 + 22_616_918 + 311_347 + 4_224;

/// Where file `name` comes from: the public repository at the pinned revision.
pub fn upstream(name: &str) -> String {
    format!("https://huggingface.co/anak10thn/pocket-tts-indonesian/resolve/{REVISION}/onnx/{name}")
}

/// Whether every file is in `dir`, whole.
pub fn installed(dir: &Path) -> bool {
    FILES.iter().all(|file| std::fs::metadata(dir.join(file.name)).is_ok_and(|meta| meta.len() == file.bytes))
}

/// Fetches what is missing, file by file, each checked against its digest.
/// Blocks: run it on its own thread.
pub fn download(dir: &Path, cancel: &AtomicBool, progress: &mut dyn FnMut(DownloadProgress)) -> Result<(), String> {
    #[cfg(feature = "pocket-id")]
    concat_vision::runtime::ready()?;
    std::fs::create_dir_all(dir).map_err(|error| format!("could not create {}: {error}", dir.display()))?;
    let mut before: u64 = 0;
    for file in FILES {
        let target = dir.join(file.name);
        if std::fs::metadata(&target).is_ok_and(|meta| meta.len() == file.bytes) {
            before += file.bytes;
            continue;
        }
        let partial = dir.join(format!("{}.part", file.name));
        let so_far = before;
        crate::fetch_model(
            &format!("pocket-tts-indonesian-{}", file.name),
            &upstream(file.name),
            &partial,
            BUNDLE_ID,
            file.bytes,
            file.sha256,
            cancel,
            &mut |report: DownloadProgress| {
                progress(DownloadProgress {
                    id: BUNDLE_ID.to_owned(),
                    received: so_far + report.received.min(file.bytes),
                    total: BUNDLE_BYTES,
                    unpacking: false,
                    done: false,
                });
            },
        )?;
        std::fs::rename(&partial, &target).map_err(|error| format!("could not finish {}: {error}", target.display()))?;
        before += file.bytes;
        if cancel.load(Ordering::Relaxed) {
            return Err("download cancelled".to_owned());
        }
    }
    progress(DownloadProgress { id: BUNDLE_ID.to_owned(), received: BUNDLE_BYTES, total: BUNDLE_BYTES, unpacking: false, done: true });
    Ok(())
}

// ---------------------------------------------------------------------------
// Tokenizer: the bundle's SentencePiece BPE model, read from its protobuf.
// ---------------------------------------------------------------------------

/// The SentencePiece model: piece to id and score, the unknown id.
pub struct Tokenizer {
    pieces: std::collections::HashMap<String, (i64, f32)>,
    unk: i64,
}

impl Tokenizer {
    /// Reads a SentencePiece `ModelProto` (only the pieces: field 1, each a
    /// message with piece = 1, score = 2, type = 3).
    pub fn from_model(bytes: &[u8]) -> Result<Tokenizer, String> {
        let mut pieces = std::collections::HashMap::new();
        let mut unk = 0i64;
        let mut index = 0i64;
        let mut reader = Proto { bytes, at: 0 };
        while let Some((field, wire)) = reader.key()? {
            if field == 1 && wire == 2 {
                let body = reader.chunk()?;
                let mut piece = Proto { bytes: body, at: 0 };
                let (mut text, mut score, mut kind) = (String::new(), 0f32, 1u64);
                while let Some((f, w)) = piece.key()? {
                    match (f, w) {
                        (1, 2) => text = String::from_utf8_lossy(piece.chunk()?).into_owned(),
                        (2, 5) => score = f32::from_le_bytes(piece.fixed4()?),
                        (3, 0) => kind = piece.varint()?,
                        _ => piece.skip(w)?,
                    }
                }
                // 2 is UNKNOWN, 3 CONTROL (<s>, </s>): never matched from text
                if kind == 2 {
                    unk = index;
                } else if kind != 3 {
                    pieces.insert(text, (index, score));
                }
                index += 1;
            } else {
                reader.skip(wire)?;
            }
        }
        if pieces.is_empty() {
            return Err("the tokenizer has no pieces".to_owned());
        }
        Ok(Tokenizer { pieces, unk })
    }

    /// Ids for `text`, as SentencePiece's BPE encodes it: lower case, runs
    /// of spaces as one, `▁` for each space and one in front, then the
    /// pair whose merge scores highest is merged until none is a piece.
    pub fn encode(&self, text: &str) -> Vec<i64> {
        let folded = fold(text);
        let words: Vec<&str> = folded.split_whitespace().collect();
        if words.is_empty() {
            return Vec::new();
        }
        let mut ids = Vec::new();
        for word in words {
            let mut parts: Vec<String> = std::iter::once("\u{2581}".to_owned())
                .chain(word.chars().map(|c| c.to_string()))
                .collect();
            // the leading ▁ joins the first letter when that is a piece
            loop {
                let mut best: Option<(usize, f32)> = None;
                for i in 0..parts.len().saturating_sub(1) {
                    let joined = format!("{}{}", parts[i], parts[i + 1]);
                    if let Some((_, score)) = self.pieces.get(&joined)
                        && best.is_none_or(|(_, b)| *score > b)
                    {
                        best = Some((i, *score));
                    }
                }
                let Some((i, _)) = best else { break };
                let next = parts.remove(i + 1);
                parts[i].push_str(&next);
            }
            for part in parts {
                match self.pieces.get(&part) {
                    Some((id, _)) => ids.push(*id),
                    None => {
                        // an unknown run: SentencePiece gives one unk for
                        // the run, not one per character
                        if ids.last() != Some(&self.unk) {
                            ids.push(self.unk);
                        }
                    }
                }
            }
        }
        ids
    }
}

/// A protobuf reader for the few wire types a SentencePiece model uses.
struct Proto<'a> {
    bytes: &'a [u8],
    at: usize,
}

impl<'a> Proto<'a> {
    fn varint(&mut self) -> Result<u64, String> {
        let mut value = 0u64;
        for shift in (0..64).step_by(7) {
            let byte = *self.bytes.get(self.at).ok_or("the tokenizer is cut short")?;
            self.at += 1;
            value |= u64::from(byte & 0x7f) << shift;
            if byte & 0x80 == 0 {
                return Ok(value);
            }
        }
        Err("the tokenizer has a bad number".to_owned())
    }

    fn key(&mut self) -> Result<Option<(u64, u64)>, String> {
        if self.at >= self.bytes.len() {
            return Ok(None);
        }
        let key = self.varint()?;
        Ok(Some((key >> 3, key & 7)))
    }

    fn chunk(&mut self) -> Result<&'a [u8], String> {
        let len = self.varint()? as usize;
        let end = self.at.checked_add(len).filter(|end| *end <= self.bytes.len()).ok_or("the tokenizer is cut short")?;
        let out = &self.bytes[self.at..end];
        self.at = end;
        Ok(out)
    }

    fn fixed4(&mut self) -> Result<[u8; 4], String> {
        let end = self.at + 4;
        let out: [u8; 4] = self.bytes.get(self.at..end).ok_or("the tokenizer is cut short")?.try_into().map_err(|_| "bad")?;
        self.at = end;
        Ok(out)
    }

    fn skip(&mut self, wire: u64) -> Result<(), String> {
        match wire {
            0 => {
                self.varint()?;
            }
            1 => self.at += 8,
            2 => {
                self.chunk()?;
            }
            5 => self.at += 4,
            _ => return Err("the tokenizer has an unknown field".to_owned()),
        }
        if self.at > self.bytes.len() {
            return Err("the tokenizer is cut short".to_owned());
        }
        Ok(())
    }
}

/// What the tokenizer's normaliser does to text, near enough for Indonesian
/// and English: full-width forms to ASCII, accents off, lower case.
fn fold(text: &str) -> String {
    text.chars()
        .map(|c| {
            let c = match c as u32 {
                0xFF01..=0xFF5E => char::from_u32(c as u32 - 0xFEE0).unwrap_or(c),
                0x3000 => ' ',
                _ => c,
            };
            plain(c)
        })
        .flat_map(char::to_lowercase)
        .collect()
}

/// A Latin letter without its accent.
fn plain(c: char) -> char {
    match c {
        'à' | 'á' | 'â' | 'ã' | 'ä' | 'å' | 'ā' | 'ă' | 'ą' => 'a',
        'À' | 'Á' | 'Â' | 'Ã' | 'Ä' | 'Å' | 'Ā' | 'Ă' | 'Ą' => 'A',
        'è' | 'é' | 'ê' | 'ë' | 'ē' | 'ė' | 'ę' | 'ě' => 'e',
        'È' | 'É' | 'Ê' | 'Ë' | 'Ē' | 'Ė' | 'Ę' | 'Ě' => 'E',
        'ì' | 'í' | 'î' | 'ï' | 'ī' | 'į' => 'i',
        'Ì' | 'Í' | 'Î' | 'Ï' | 'Ī' | 'Į' => 'I',
        'ò' | 'ó' | 'ô' | 'õ' | 'ö' | 'ø' | 'ō' | 'ő' => 'o',
        'Ò' | 'Ó' | 'Ô' | 'Õ' | 'Ö' | 'Ø' | 'Ō' | 'Ő' => 'O',
        'ù' | 'ú' | 'û' | 'ü' | 'ū' | 'ů' | 'ű' | 'ų' => 'u',
        'Ù' | 'Ú' | 'Û' | 'Ü' | 'Ū' | 'Ů' | 'Ű' | 'Ų' => 'U',
        'ç' | 'ć' | 'č' => 'c',
        'Ç' | 'Ć' | 'Č' => 'C',
        'ñ' | 'ń' | 'ň' => 'n',
        'Ñ' | 'Ń' | 'Ň' => 'N',
        'ý' | 'ÿ' => 'y',
        'Ý' => 'Y',
        'š' | 'ś' => 's',
        'Š' | 'Ś' => 'S',
        'ž' | 'ź' | 'ż' => 'z',
        'Ž' | 'Ź' | 'Ż' => 'Z',
        other => other,
    }
}

// ---------------------------------------------------------------------------
// Text preparation
// ---------------------------------------------------------------------------

/// The sentences to read, each as the model wants it: numbers, money and
/// dates spelled out (Indonesian), only letters and `, . ?` left (the
/// model's whole alphabet), a capital in front and a stop at the end.
pub fn sentences(text: &str) -> Vec<String> {
    let spelled = concat_audio_ai::text_id::normalise(text.trim());
    let mut cleaned = String::with_capacity(spelled.len());
    for c in spelled.chars() {
        let c = match c {
            '!' | ';' => '.',
            ':' => ',',
            '\n' | '\r' | '\t' | '-' | '–' | '—' | '/' | '(' | ')' | '[' | ']' => ' ',
            '"' | '\'' | '`' | '\u{201C}' | '\u{201D}' | '\u{2018}' | '\u{2019}' | '*' | '_' => continue,
            other => other,
        };
        let folded = plain(c);
        if folded.is_alphanumeric() || folded == ' ' || folded == ',' || folded == '.' || folded == '?' {
            cleaned.push(folded);
        } else {
            cleaned.push(' ');
        }
    }
    let mut out = Vec::new();
    let mut current = String::new();
    for c in cleaned.chars() {
        current.push(c);
        if c == '.' || c == '?' {
            push_sentence(&mut out, &current);
            current.clear();
        }
    }
    push_sentence(&mut out, &current);
    // a sentence too long for one pass is cut at its commas, then its words
    out.into_iter().flat_map(|sentence| split_long(&sentence)).collect()
}

fn push_sentence(out: &mut Vec<String>, raw: &str) {
    let words: Vec<&str> = raw.split_whitespace().collect();
    let mut joined = words.join(" ");
    // stray stops and commas alone are no sentence
    if !joined.chars().any(char::is_alphanumeric) {
        return;
    }
    while joined.starts_with([',', '.', '?']) {
        joined.remove(0);
        joined = joined.trim_start().to_owned();
    }
    if joined.chars().last().is_some_and(char::is_alphanumeric) || joined.ends_with(',') {
        joined = joined.trim_end_matches(',').to_owned();
        joined.push('.');
    }
    let mut chars = joined.chars();
    let capital = chars.next().map(|first| first.to_uppercase().collect::<String>() + chars.as_str());
    if let Some(sentence) = capital {
        out.push(sentence);
    }
}

/// The most words one pass reads well (the bundle's 50-token limit, with
/// room for long words).
const WORDS_PER_PASS: usize = 24;

fn split_long(sentence: &str) -> Vec<String> {
    let words: Vec<&str> = sentence.split_whitespace().collect();
    if words.len() <= WORDS_PER_PASS {
        return vec![sentence.to_owned()];
    }
    let mut out = Vec::new();
    let mut part: Vec<&str> = Vec::new();
    for word in words {
        part.push(word);
        let at_comma = word.ends_with(',') && part.len() >= WORDS_PER_PASS / 2;
        if at_comma || part.len() >= WORDS_PER_PASS {
            push_sentence(&mut out, &part.join(" "));
            part.clear();
        }
    }
    if !part.is_empty() {
        push_sentence(&mut out, &part.join(" "));
    }
    out
}

/// How many frames to keep after the model says it is done: short lines
/// trail off with more.
#[cfg_attr(not(feature = "pocket-id"), allow(dead_code))]
fn frames_after_end(sentence: &str) -> usize {
    if sentence.split_whitespace().count() <= 4 { 5 } else { 3 }
}

/// A short sentence is read better with room in front of it, as the
/// reference does.
#[cfg_attr(not(feature = "pocket-id"), allow(dead_code))]
fn padded(sentence: &str) -> String {
    if sentence.split_whitespace().count() < 5 {
        format!("        {sentence}")
    } else {
        sentence.to_owned()
    }
}

// ---------------------------------------------------------------------------
// `.npy` (the BOS frame)
// ---------------------------------------------------------------------------

/// The floats of a little-endian float32 `.npy` file, and its shape.
pub fn read_npy(bytes: &[u8]) -> Result<(Vec<usize>, Vec<f32>), String> {
    if bytes.len() < 10 || &bytes[..6] != b"\x93NUMPY" {
        return Err("not a .npy file".to_owned());
    }
    let (header_len, start) = match bytes[6] {
        1 => (u16::from_le_bytes([bytes[8], bytes[9]]) as usize, 10),
        _ => {
            let raw: [u8; 4] = bytes.get(8..12).ok_or("bad .npy")?.try_into().map_err(|_| "bad .npy")?;
            (u32::from_le_bytes(raw) as usize, 12)
        }
    };
    let header = std::str::from_utf8(bytes.get(start..start + header_len).ok_or("bad .npy")?).map_err(|_| "bad .npy header")?;
    if !header.contains("'<f4'") || header.contains("'fortran_order': True") {
        return Err("the .npy is not little-endian float32 in C order".to_owned());
    }
    let shape_text = header
        .split("'shape':")
        .nth(1)
        .and_then(|rest| rest.split('(').nth(1))
        .and_then(|rest| rest.split(')').next())
        .ok_or("the .npy has no shape")?;
    let shape: Vec<usize> = shape_text.split(',').filter_map(|d| d.trim().parse().ok()).collect();
    let data: Vec<f32> = bytes[start + header_len..]
        .chunks_exact(4)
        .map(|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]]))
        .collect();
    if data.len() != shape.iter().product::<usize>() {
        return Err("the .npy holds the wrong number of values".to_owned());
    }
    Ok((shape, data))
}

// ---------------------------------------------------------------------------
// The engine (ONNX Runtime)
// ---------------------------------------------------------------------------

#[cfg(feature = "pocket-id")]
pub use engine::Engine;

#[cfg(feature = "pocket-id")]
mod engine {
    use super::*;
    use std::sync::Mutex;
    use ort::session::Session;
    use ort::value::{DynValue, Tensor, TensorElementType};

    /// The sampling temperature the reference uses.
    const TEMPERATURE: f32 = 0.7;
    /// The end-of-speech logit above which the line is done.
    const EOS_THRESHOLD: f32 = -4.0;
    /// The most frames a sentence may run (40 s).
    const MAX_FRAMES: usize = 500;
    /// Latent frames the decoder takes at a time.
    const DECODE_CHUNK: usize = 15;
    /// The silence between sentences, in samples.
    const GAP: usize = SAMPLE_RATE as usize / 4;

    /// The five networks, the tokenizer and the BOS frame, loaded once.
    pub struct Engine {
        tokenizer: Tokenizer,
        bos: Vec<f32>,
        text: Mutex<Session>,
        main: Mutex<Session>,
        flow: Mutex<Session>,
        encoder: Mutex<Session>,
        decoder: Mutex<Session>,
        /// The last recording's voice frames, so a second read of the same
        /// voice skips the encoder.
        voice: Mutex<Option<(u64, Vec<f32>)>>,
    }

    fn session(path: &Path) -> Result<Session, String> {
        concat_vision::runtime::ready()?;
        let threads = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(1).clamp(1, 4);
        Session::builder()
            .map_err(|error| format!("onnx runtime: {error}"))?
            .with_intra_threads(threads)
            .map_err(|error| format!("onnx runtime: {error}"))?
            .commit_from_file(path)
            .map_err(|error| format!("{}: {error}", path.display()))
    }

    type Fed = (std::borrow::Cow<'static, str>, ort::session::SessionInputValue<'static>);

    fn fed(name: impl Into<std::borrow::Cow<'static, str>>, value: DynValue) -> Fed {
        (name.into(), value.into())
    }

    fn f32s(dims: Vec<usize>, data: Vec<f32>) -> Result<DynValue, String> {
        Tensor::from_array((dims, data)).map(|t| t.into_dyn()).map_err(|error| format!("pocket input: {error}"))
    }

    /// Zero states for every `state_*` input of `session`, dynamic sizes
    /// as empty, in the dtype each asks for.
    fn zero_states(session: &Session) -> Result<Vec<(String, DynValue)>, String> {
        let mut out = Vec::new();
        for input in session.inputs() {
            let name = input.name();
            if !name.starts_with("state_") {
                continue;
            }
            let ty = input.dtype();
            let dims: Vec<usize> = ty.tensor_shape().map(|shape| shape.iter().map(|d| (*d).max(0) as usize).collect()).unwrap_or_default();
            let count: usize = dims.iter().product();
            let value = match ty.tensor_type() {
                Some(TensorElementType::Float16) => Tensor::from_array((dims, vec![half::f16::ZERO; count])).map(|t| t.into_dyn()),
                Some(TensorElementType::Int64) => Tensor::from_array((dims, vec![0i64; count])).map(|t| t.into_dyn()),
                Some(TensorElementType::Bool) => Tensor::from_array((dims, vec![false; count])).map(|t| t.into_dyn()),
                _ => Tensor::from_array((dims, vec![0f32; count])).map(|t| t.into_dyn()),
            }
            .map_err(|error| format!("pocket state {name}: {error}"))?;
            out.push((name.to_owned(), value));
        }
        Ok(out)
    }

    /// Runs `session` with `inputs` and `states`, returning the named
    /// outputs and the next states (each `out_state_N` as `state_N`).
    /// Named float outputs (shape, values), and the next states.
    type Stepped = (Vec<(Vec<usize>, Vec<f32>)>, Vec<(String, DynValue)>);

    fn step(session: &mut Session, mut inputs: Vec<Fed>, states: Vec<(String, DynValue)>, wanted: &[&str]) -> Result<Stepped, String> {
        let names: Vec<String> = states.iter().map(|(name, _)| name.clone()).collect();
        for (name, value) in states {
            inputs.push(fed(name, value));
        }
        let mut outputs = session.run(inputs).map_err(|error| format!("pocket: {error}"))?;
        let mut values = Vec::new();
        for want in wanted {
            let value = outputs.get(*want).ok_or_else(|| format!("pocket: no output {want}"))?;
            let (shape, data) = value.try_extract_tensor::<f32>().map_err(|error| format!("pocket {want}: {error}"))?;
            values.push((shape.iter().map(|d| (*d).max(0) as usize).collect(), data.to_vec()));
        }
        let mut next = Vec::with_capacity(names.len());
        for name in names {
            let out = format!("out_{name}");
            let value = outputs.remove(out.as_str()).ok_or_else(|| format!("pocket: no output {out}"))?;
            next.push((name, value));
        }
        Ok((values, next))
    }

    impl Engine {
        /// Loads the bundle in `dir`.
        pub fn load(dir: &Path) -> Result<Engine, String> {
            let read = |name: &str| std::fs::read(dir.join(name)).map_err(|error| format!("{name}: {error}"));
            let tokenizer = Tokenizer::from_model(&read("tokenizer.model")?)?;
            let (_, bos) = read_npy(&read("bos_before_voice.npy")?)?;
            if bos.len() % 1024 != 0 {
                return Err("the BOS frame is not 1024 wide".to_owned());
            }
            let open = |name: &str| session(&dir.join(name)).map(Mutex::new);
            Ok(Engine {
                tokenizer,
                bos,
                text: open("text_conditioner.onnx")?,
                main: open("flow_lm_main_int8.onnx")?,
                flow: open("flow_lm_flow_int8.onnx")?,
                encoder: open("mimi_encoder.onnx")?,
                decoder: open("mimi_decoder_int8.onnx")?,
                voice: Mutex::new(None),
            })
        }

        /// The voice frames for `samples` (24 kHz mono), BOS in front.
        fn voice_frames(&self, samples: &[f32]) -> Result<Vec<f32>, String> {
            let key = samples.iter().fold(samples.len() as u64, |h, s| h.wrapping_mul(1_099_511_628_211) ^ u64::from(s.to_bits()));
            if let Ok(held) = self.voice.lock()
                && let Some((_, frames)) = held.as_ref().filter(|(k, _)| *k == key)
            {
                return Ok(frames.clone());
            }
            let mut audio: Vec<f32> = samples.iter().take(30 * SAMPLE_RATE as usize).copied().collect();
            let peak = audio.iter().fold(0f32, |p, s| p.max(s.abs()));
            if peak > 1.0 {
                audio.iter_mut().for_each(|s| *s /= peak);
            }
            let n = audio.len();
            let mut encoder = self.encoder.lock().map_err(|_| "pocket encoder poisoned")?;
            let outputs = encoder.run(vec![fed("audio", f32s(vec![1, 1, n], audio)?)]).map_err(|error| format!("pocket voice: {error}"))?;
            let (_, out) = outputs[0].try_extract_tensor::<f32>().map_err(|error| format!("pocket voice: {error}"))?;
            let mut frames = self.bos.clone();
            frames.extend_from_slice(out);
            if let Ok(mut held) = self.voice.lock() {
                *held = Some((key, frames.clone()));
            }
            Ok(frames)
        }

        /// Reads `text` in the voice of `reference` (24 kHz mono). `progress`
        /// gets the share of sentences done; `cancel` stops between frames.
        pub fn speak(&self, text: &str, reference: &[f32], cancel: &AtomicBool, progress: &mut dyn FnMut(f32)) -> Result<Vec<f32>, String> {
            let lines = sentences(text);
            if lines.is_empty() {
                return Err("nothing to say: the text is empty".to_owned());
            }
            let voice = self.voice_frames(reference)?;
            let voice_frames = voice.len() / 1024;
            let mut rng = Normal::seeded();
            let mut audio = Vec::new();
            for (index, line) in lines.iter().enumerate() {
                let ids = self.tokenizer.encode(&padded(line));
                if ids.is_empty() {
                    continue;
                }
                // the text's embeddings
                let embeddings = {
                    let mut text_session = self.text.lock().map_err(|_| "pocket text poisoned")?;
                    let n = ids.len();
                    let out = text_session
                        .run(vec![fed("token_ids", Tensor::from_array((vec![1, n], ids)).map(|t| t.into_dyn()).map_err(|e| e.to_string())?)])
                        .map_err(|error| format!("pocket text: {error}"))?;
                    let (_, data) = out[0].try_extract_tensor::<f32>().map_err(|error| format!("pocket text: {error}"))?;
                    data.to_vec()
                };
                let text_frames = embeddings.len() / 1024;

                let mut main = self.main.lock().map_err(|_| "pocket main poisoned")?;
                let mut states = zero_states(&main)?;
                // the voice, then the text, conditioned in
                for (frames, count) in [(voice.clone(), voice_frames), (embeddings, text_frames)] {
                    let (_, next) = step(
                        &mut main,
                        vec![fed("sequence", f32s(vec![1, 0, 32], Vec::new())?), fed("text_embeddings", f32s(vec![1, count, 1024], frames)?)],
                        states,
                        &[],
                    )?;
                    states = next;
                }
                // one latent frame at a time
                let mut flow = self.flow.lock().map_err(|_| "pocket flow poisoned")?;
                let mut current = vec![f32::NAN; 32];
                let mut latents: Vec<f32> = Vec::new();
                let mut ended: Option<usize> = None;
                let tail = frames_after_end(line);
                for frame in 0..MAX_FRAMES {
                    if cancel.load(Ordering::Relaxed) {
                        return Err("speech generation cancelled".to_owned());
                    }
                    let (values, next) = step(
                        &mut main,
                        vec![fed("sequence", f32s(vec![1, 1, 32], current.clone())?), fed("text_embeddings", f32s(vec![1, 0, 1024], Vec::new())?)],
                        states,
                        &["conditioning", "eos_logit"],
                    )?;
                    states = next;
                    let conditioning = values[0].1.clone();
                    let eos = values[1].1.first().copied().unwrap_or(f32::NEG_INFINITY);
                    if ended.is_none() && eos > EOS_THRESHOLD {
                        ended = Some(frame);
                    }
                    if ended.is_some_and(|at| frame > at + tail) {
                        break;
                    }
                    let mut x: Vec<f32> = (0..32).map(|_| rng.next() * TEMPERATURE.sqrt()).collect();
                    // one flow step from s = 0 to t = 1
                    let out = flow
                        .run(vec![
                            fed("c", f32s(vec![conditioning.len()], conditioning)?),
                            fed("s", f32s(vec![1, 1], vec![0.0])?),
                            fed("t", f32s(vec![1, 1], vec![1.0])?),
                            fed("x", f32s(vec![1, 32], x.clone())?),
                        ])
                        .map_err(|error| format!("pocket flow: {error}"))?;
                    let (_, direction) = out[0].try_extract_tensor::<f32>().map_err(|error| format!("pocket flow: {error}"))?;
                    for (value, d) in x.iter_mut().zip(direction.iter()) {
                        *value += d;
                    }
                    latents.extend_from_slice(&x);
                    current = x;
                }
                drop(flow);
                drop(main);

                // the latents to sound, in chunks
                let mut decoder = self.decoder.lock().map_err(|_| "pocket decoder poisoned")?;
                let mut dstates = zero_states(&decoder)?;
                let frames = latents.len() / 32;
                let mut at = 0;
                while at < frames {
                    let take = (frames - at).min(DECODE_CHUNK);
                    let chunk = latents[at * 32..(at + take) * 32].to_vec();
                    let (values, next) = step(&mut decoder, vec![fed("latent", f32s(vec![1, take, 32], chunk)?)], dstates, &["audio_frame"])?;
                    dstates = next;
                    audio.extend_from_slice(&values[0].1);
                    at += take;
                }
                if index + 1 < lines.len() {
                    audio.extend(std::iter::repeat_n(0.0, GAP));
                }
                progress((index + 1) as f32 / lines.len() as f32);
            }
            Ok(audio)
        }
    }

    /// Standard normal numbers (Box-Muller over a xorshift), seeded from
    /// the clock: the reading varies a little each time, as the reference's.
    struct Normal {
        state: u64,
        spare: Option<f32>,
    }

    impl Normal {
        fn seeded() -> Normal {
            let seed = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_nanos() as u64).unwrap_or(0x9E37_79B9);
            Normal { state: seed | 1, spare: None }
        }

        fn uniform(&mut self) -> f32 {
            self.state ^= self.state << 13;
            self.state ^= self.state >> 7;
            self.state ^= self.state << 17;
            ((self.state >> 40) as f32 + 0.5) / (1u64 << 24) as f32
        }

        fn next(&mut self) -> f32 {
            if let Some(spare) = self.spare.take() {
                return spare;
            }
            let (u, v) = (self.uniform(), self.uniform());
            let r = (-2.0 * u.ln()).sqrt();
            let a = std::f32::consts::TAU * v;
            self.spare = Some(r * a.sin());
            r * a.cos()
        }
    }
}

/// The bundle folder under the models folder.
pub fn bundle_dir(models: &Path) -> PathBuf {
    models.join(BUNDLE_ID)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The real tokenizer, when it has been put in `testdata/` (not committed).
    fn real() -> Option<Tokenizer> {
        let path = Path::new(env!("CARGO_MANIFEST_DIR")).join("testdata/pocket-id-tokenizer.model");
        std::fs::read(path).ok().and_then(|bytes| Tokenizer::from_model(&bytes).ok())
    }

    #[test]
    fn the_bpe_matches_sentencepiece_on_the_real_model() {
        let Some(tokenizer) = real() else { return };
        // expected ids from SentencePiece itself on the same file
        let cases: &[(&str, &[i64])] = &[
            ("Halo semua, selamat datang di SimpulCut.", &[343, 3988, 446, 3990, 1384, 813, 25, 3457, 71, 3993, 70, 3989]),
            ("halo semua", &[343, 3988, 446]),
            ("        Harga lima belas ribu rupiah.", &[956, 468, 536, 1286, 1136, 3989]),
            ("Hello world.", &[43, 36, 3983, 3988, 3780, 3983, 3981, 3989]),
            ("Apa kabar? Baik baik saja, terima kasih.", &[221, 2592, 3996, 328, 328, 411, 3990, 1022, 935, 3989]),
        ];
        for (text, expected) in cases {
            assert_eq!(&tokenizer.encode(text), expected, "{text}");
        }
    }

    #[test]
    fn a_tiny_model_merges_by_score() {
        // pieces: ▁ (3), a (4), b (5), ▁a (6, -1.0), ab (7, -2.0), ▁ab (8, -3.0)
        fn piece(text: &str, score: f32, kind: u64) -> Vec<u8> {
            let mut body = vec![0x0a, text.len() as u8];
            body.extend_from_slice(text.as_bytes());
            body.push(0x15);
            body.extend_from_slice(&score.to_le_bytes());
            body.push(0x18);
            body.push(kind as u8);
            let mut out = vec![0x0a, body.len() as u8];
            out.extend(body);
            out
        }
        let mut model = Vec::new();
        for (text, score, kind) in [("<unk>", 0.0, 2), ("<s>", 0.0, 3), ("</s>", 0.0, 3), ("\u{2581}", -9.0, 1), ("a", -9.0, 1), ("b", -9.0, 1), ("\u{2581}a", -1.0, 1), ("ab", -2.0, 1), ("\u{2581}ab", -3.0, 1)] {
            model.extend(piece(text, score, kind));
        }
        let tokenizer = Tokenizer::from_model(&model).expect("parses");
        // ▁ a b: ▁a scores highest, then ▁a+b = ▁ab
        assert_eq!(tokenizer.encode("AB"), vec![8]);
        // an unknown character is one unk
        assert_eq!(tokenizer.encode("a zz"), vec![6, 3, 0]);
    }

    #[test]
    fn text_is_prepared_into_the_models_alphabet() {
        let lines = sentences("halo semua! harga Rp15.000; \"keren\" kan?");
        assert_eq!(lines[0], "Halo semua.");
        assert!(lines[1].starts_with("Harga lima belas ribu rupiah."), "{lines:?}");
        assert!(lines.iter().all(|l| l.chars().all(|c| c.is_alphanumeric() || " ,.?".contains(c))));
        assert_eq!(sentences("  ...  "), Vec::<String>::new());
        assert_eq!(sentences("tanpa titik"), vec!["Tanpa titik.".to_owned()]);
    }

    #[test]
    fn long_sentences_are_cut() {
        let long = (0..60).map(|i| format!("kata{i}")).collect::<Vec<_>>().join(" ");
        let lines = sentences(&long);
        assert!(lines.len() >= 3);
        assert!(lines.iter().all(|l| l.split_whitespace().count() <= WORDS_PER_PASS));
    }

    #[test]
    fn the_npy_reader_reads_float32() {
        let header = "{'descr': '<f4', 'fortran_order': False, 'shape': (1, 2), }";
        let mut bytes = b"\x93NUMPY\x01\x00".to_vec();
        let pad = (64 - (10 + header.len() + 1) % 64) % 64;
        let full = format!("{header}{}\n", " ".repeat(pad));
        bytes.extend((full.len() as u16).to_le_bytes());
        bytes.extend(full.as_bytes());
        bytes.extend(1.5f32.to_le_bytes());
        bytes.extend((-2.0f32).to_le_bytes());
        let (shape, data) = read_npy(&bytes).unwrap();
        assert_eq!(shape, vec![1, 2]);
        assert_eq!(data, vec![1.5, -2.0]);
    }

    #[test]
    fn the_pins_add_up() {
        assert_eq!(FILES.iter().map(|f| f.bytes).sum::<u64>(), BUNDLE_BYTES);
        assert!(FILES.iter().all(|f| f.sha256.len() == 64));
        assert!(upstream("x").contains(REVISION));
    }
}

/// 16-bit mono PCM WAV bytes for `samples` at `rate` (Chatterbox, which has
/// the same helper, is not part of every build).
pub fn wav_bytes(samples: &[f32], rate: u32) -> Vec<u8> {
    let data_len = (samples.len() * 2) as u32;
    let mut out = Vec::with_capacity(44 + samples.len() * 2);
    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&(36 + data_len).to_le_bytes());
    out.extend_from_slice(b"WAVEfmt ");
    out.extend_from_slice(&16u32.to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(&rate.to_le_bytes());
    out.extend_from_slice(&(rate * 2).to_le_bytes());
    out.extend_from_slice(&2u16.to_le_bytes());
    out.extend_from_slice(&16u16.to_le_bytes());
    out.extend_from_slice(b"data");
    out.extend_from_slice(&data_len.to_le_bytes());
    for &sample in samples {
        let value = (sample.clamp(-1.0, 1.0) * 32767.0).round() as i16;
        out.extend_from_slice(&value.to_le_bytes());
    }
    out
}
