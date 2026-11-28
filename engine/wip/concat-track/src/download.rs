// SPDX-License-Identifier: AGPL-3.0-or-later

//! Getting the Select object pack onto the phone, seeing whether it is
//! there, taking it off. The same loop concat-clip's pack uses.
//!
//! The fetching itself is the engine's: `concat_host::models::fetch`, which
//! streams to a `.part` file, resumes one cut short, tries the mirrors,
//! checks the SHA-256 and stops at the next chunk when the cancel flag is
//! set. This loop is the same one `assist_download` runs around it: skip
//! what is already there, fetch the rest into `.part`, rename when whole.

use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};

use crate::catalog::{self, PackFile};

/// The fetcher's shape: `concat_host::models::fetch`'s signature (file id,
/// upstream URL, partial path, expected size, SHA-256, cancel flag, the
/// message a cancel fails with, progress(received, total)).
pub type Fetch<'a> = dyn FnMut(&str, &str, &Path, u64, &str, &AtomicBool, &str, &mut dyn FnMut(u64, u64)) -> Result<(u64, u64), String>
    + 'a;

/// What a cancel fails with.
pub const CANCELLED: &str = "download cancelled";

/// Fetches every file of the pack missing from `dir` through `fetch`,
/// reporting the share of the whole pack done (0..1) to `progress`.
pub fn download(
    dir: &Path,
    cancel: &AtomicBool,
    fetch: &mut Fetch<'_>,
    progress: &mut dyn FnMut(f32),
) -> Result<(), String> {
    std::fs::create_dir_all(dir).map_err(|error| format!("could not create {}: {error}", dir.display()))?;
    let total = catalog::bytes().max(1);
    let mut before = 0u64;
    for file in catalog::FILES {
        if cancel.load(Ordering::Relaxed) {
            return Err(CANCELLED.to_owned());
        }
        let target = dir.join(file.name);
        if whole(dir, file) {
            before += file.bytes;
            progress((before as f64 / total as f64) as f32);
            continue;
        }
        let partial = dir.join(format!("{}.part", file.name));
        fetch(
            &format!("select-edgetam-{}", file.name),
            file.url,
            &partial,
            file.bytes,
            file.sha256,
            cancel,
            CANCELLED,
            &mut |received, _| progress(((before + received) as f64 / total as f64).min(1.0) as f32),
        )?;
        std::fs::rename(&partial, &target)
            .map_err(|error| format!("could not finish {}: {error}", target.display()))?;
        before += file.bytes;
    }
    progress(1.0);
    Ok(())
}

/// Whether the pack is in `dir`, and the bytes it takes there (the files
/// and any `.part` left over).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Status {
    /// Every file is there at its full size.
    pub installed: bool,
    /// What the folder holds, in bytes.
    pub bytes: u64,
}

/// The pack's state in `dir`.
pub fn status(dir: &Path) -> Status {
    let installed = catalog::FILES.iter().all(|file| whole(dir, file));
    let bytes = std::fs::read_dir(dir)
        .map(|entries| {
            entries
                .flatten()
                .filter_map(|entry| entry.metadata().ok())
                .filter(|meta| meta.is_file())
                .map(|meta| meta.len())
                .sum()
        })
        .unwrap_or(0);
    Status { installed, bytes }
}

/// Removes the pack: every file and partial download.
pub fn delete(dir: &Path) -> Result<(), String> {
    match std::fs::remove_dir_all(dir) {
        Ok(()) => Ok(()),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(format!("could not remove {}: {error}", dir.display())),
    }
}

/// `file` is in `dir` at its full size. The SHA-256 was checked when it was
/// fetched; hashing 65 MB on every open would cost a second or two.
fn whole(dir: &Path, file: &PackFile) -> bool {
    std::fs::metadata(dir.join(file.name)).is_ok_and(|meta| meta.is_file() && meta.len() == file.bytes)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    fn scratch(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("concat-track-dl-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        dir
    }

    /// Writes `bytes` zeros where the real fetcher would write the file,
    /// in two chunks, reporting progress; counts its calls.
    #[allow(clippy::type_complexity)]
    fn fake(calls: &mut Vec<String>) -> impl FnMut(&str, &str, &Path, u64, &str, &AtomicBool, &str, &mut dyn FnMut(u64, u64)) -> Result<(u64, u64), String> + '_ {
        move |id, url, partial, bytes, sha, cancel, cancelled, progress| {
            assert!(url.contains(catalog::REVISION));
            assert_eq!(sha.len(), 64);
            assert!(partial.to_string_lossy().ends_with(".part"));
            calls.push(id.to_owned());
            let mut out = std::fs::File::create(partial).map_err(|e| e.to_string())?;
            let half = bytes / 2;
            for chunk in [half, bytes - half] {
                if cancel.load(Ordering::Relaxed) {
                    return Err(cancelled.to_owned());
                }
                // sparse: set the length, do not write 65 MB of zeros
                out.flush().map_err(|e| e.to_string())?;
                let len = out.metadata().map_err(|e| e.to_string())?.len();
                out.set_len(len + chunk).map_err(|e| e.to_string())?;
                progress(len + chunk, bytes);
            }
            Ok((bytes, bytes))
        }
    }

    #[test]
    fn fetches_what_is_missing_then_reports_installed() {
        let dir = scratch("all");
        assert_eq!(status(&dir), Status { installed: false, bytes: 0 });
        let mut calls = Vec::new();
        let mut seen = Vec::new();
        let cancel = AtomicBool::new(false);
        download(&dir, &cancel, &mut fake(&mut calls), &mut |share| seen.push(share)).unwrap();
        assert_eq!(calls.len(), 4);
        assert!(seen.windows(2).all(|pair| pair[0] <= pair[1] + 1e-6), "progress only grows");
        assert_eq!(seen.last(), Some(&1.0));
        let now = status(&dir);
        assert!(now.installed);
        assert_eq!(now.bytes, catalog::bytes());
        assert!(!dir.join(format!("{}.part", "vision_encoder.onnx")).exists());

        // nothing to fetch the second time
        let mut again = Vec::new();
        download(&dir, &cancel, &mut fake(&mut again), &mut |_| {}).unwrap();
        assert!(again.is_empty());

        // a file cut short is fetched again; the others are not
        std::fs::OpenOptions::new().write(true).open(dir.join("memory_encoder.onnx")).unwrap().set_len(10).unwrap();
        assert!(!status(&dir).installed);
        let mut third = Vec::new();
        download(&dir, &cancel, &mut fake(&mut third), &mut |_| {}).unwrap();
        assert_eq!(third, vec!["select-edgetam-memory_encoder.onnx".to_owned()]);

        delete(&dir).unwrap();
        assert_eq!(status(&dir), Status { installed: false, bytes: 0 });
        delete(&dir).unwrap();
    }

    #[test]
    fn cancel_stops_and_leaves_nothing_installed() {
        let dir = scratch("cancel");
        let cancel = AtomicBool::new(true);
        let mut calls = Vec::new();
        let result = download(&dir, &cancel, &mut fake(&mut calls), &mut |_| {});
        assert_eq!(result, Err(CANCELLED.to_owned()));
        assert!(calls.is_empty());
        assert!(!status(&dir).installed);

        // cancelled mid-file by the fetcher: the error comes back, no rename
        let cancel = AtomicBool::new(false);
        let mut failing = |_: &str, _: &str, partial: &Path, _: u64, _: &str, _: &AtomicBool, cancelled: &str, _: &mut dyn FnMut(u64, u64)| {
            std::fs::write(partial, b"half").unwrap();
            Err(cancelled.to_owned())
        };
        assert_eq!(download(&dir, &cancel, &mut failing, &mut |_| {}), Err(CANCELLED.to_owned()));
        assert!(!dir.join("vision_encoder.onnx").exists());
        assert!(dir.join(format!("{}.part", "vision_encoder.onnx")).exists(), "kept to resume");
        delete(&dir).unwrap();
    }
}
