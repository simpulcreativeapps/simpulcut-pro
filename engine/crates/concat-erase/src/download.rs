// SPDX-License-Identifier: AGPL-3.0-or-later

//! Getting a pack onto the phone, seeing whether it is there, taking it off.
//!
//! The fetching itself is the engine's: `concat_host::models::fetch`, which
//! streams to a `.part` file, resumes one cut short, tries the mirrors,
//! checks the SHA-256 and stops at the next chunk when the cancel flag is
//! set. This loop is the one concat-clip and `assist_download` run around
//! it: skip what is already there, fetch the rest into `.part`, rename when
//! whole.

use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};

use crate::catalog::{PackFile, PackInfo};

/// The fetcher's shape: `concat_host::models::fetch`'s signature (file id,
/// upstream URL, partial path, expected size, SHA-256, cancel flag, the
/// message a cancel fails with, progress(received, total)).
pub type Fetch<'a> = dyn FnMut(&str, &str, &Path, u64, &str, &AtomicBool, &str, &mut dyn FnMut(u64, u64)) -> Result<(u64, u64), String>
    + 'a;

/// What a cancel fails with.
pub const CANCELLED: &str = "download cancelled";

/// Fetches every file of `pack` missing from `dir` through `fetch`,
/// reporting the share of the whole pack done (0..1) to `progress`.
pub fn download(
    pack: &PackInfo,
    dir: &Path,
    cancel: &AtomicBool,
    fetch: &mut Fetch<'_>,
    progress: &mut dyn FnMut(f32),
) -> Result<(), String> {
    std::fs::create_dir_all(dir).map_err(|error| format!("could not create {}: {error}", dir.display()))?;
    let total = pack.bytes().max(1);
    let mut before = 0u64;
    for file in pack.files {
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
            &format!("{}-{}", pack.folder, file.name),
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

/// Whether a pack is in its folder, and the bytes it takes there.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Status {
    /// Every file is there at its full size.
    pub installed: bool,
    /// What the folder holds, in bytes (any `.part` left over included).
    pub bytes: u64,
}

/// The state of `pack` in `dir`.
pub fn status(pack: &PackInfo, dir: &Path) -> Status {
    let installed = pack.files.iter().all(|file| whole(dir, file));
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

/// Removes the pack's folder.
pub fn delete(dir: &Path) -> Result<(), String> {
    match std::fs::remove_dir_all(dir) {
        Ok(()) => Ok(()),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(format!("could not remove {}: {error}", dir.display())),
    }
}

/// `file` is in `dir` at its full size. The SHA-256 was checked when it was
/// fetched; hashing 200 MB on every open would cost seconds.
fn whole(dir: &Path, file: &PackFile) -> bool {
    std::fs::metadata(dir.join(file.name)).is_ok_and(|meta| meta.is_file() && meta.len() == file.bytes)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::catalog::{HQ, STANDARD};

    fn scratch(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("concat-erase-dl-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        dir
    }

    /// Makes a sparse file of the expected size where the real fetcher
    /// would write it, in two chunks; counts its calls.
    #[allow(clippy::type_complexity)]
    fn fake(calls: &mut Vec<String>) -> impl FnMut(&str, &str, &Path, u64, &str, &AtomicBool, &str, &mut dyn FnMut(u64, u64)) -> Result<(u64, u64), String> + '_ {
        move |id, url, partial, bytes, sha, cancel, cancelled, progress| {
            assert!(url.starts_with("https://huggingface.co/"));
            assert_eq!(sha.len(), 64);
            assert!(partial.to_string_lossy().ends_with(".part"));
            calls.push(id.to_owned());
            let out = std::fs::File::create(partial).map_err(|e| e.to_string())?;
            let half = bytes / 2;
            let mut len = 0;
            for chunk in [half, bytes - half] {
                if cancel.load(Ordering::Relaxed) {
                    return Err(cancelled.to_owned());
                }
                len += chunk;
                out.set_len(len).map_err(|e| e.to_string())?;
                progress(len, bytes);
            }
            Ok((bytes, bytes))
        }
    }

    #[test]
    fn fetches_each_pack_into_its_own_folder() {
        for pack in [&STANDARD, &HQ] {
            let dir = scratch(pack.folder);
            assert_eq!(status(pack, &dir), Status { installed: false, bytes: 0 });
            let mut calls = Vec::new();
            let mut seen = Vec::new();
            let cancel = AtomicBool::new(false);
            download(pack, &dir, &cancel, &mut fake(&mut calls), &mut |share| seen.push(share)).unwrap();
            assert_eq!(calls.len(), pack.files.len());
            assert!(calls[0].starts_with(pack.folder));
            assert!(seen.windows(2).all(|p| p[0] <= p[1] + 1e-6));
            assert_eq!(seen.last(), Some(&1.0));
            let now = status(pack, &dir);
            assert!(now.installed);
            assert_eq!(now.bytes, pack.bytes());
            // nothing fetched the second time
            let mut again = Vec::new();
            download(pack, &dir, &cancel, &mut fake(&mut again), &mut |_| {}).unwrap();
            assert!(again.is_empty());
            delete(&dir).unwrap();
            assert!(!status(pack, &dir).installed);
            delete(&dir).unwrap();
        }
    }

    #[test]
    fn a_cancel_leaves_the_part_to_resume() {
        let dir = scratch("cancel");
        let cancel = AtomicBool::new(true);
        let mut calls = Vec::new();
        assert_eq!(
            download(&STANDARD, &dir, &cancel, &mut fake(&mut calls), &mut |_| {}),
            Err(CANCELLED.to_owned())
        );
        assert!(calls.is_empty());
        let cancel = AtomicBool::new(false);
        let mut failing = |_: &str, _: &str, partial: &Path, _: u64, _: &str, _: &AtomicBool, cancelled: &str, _: &mut dyn FnMut(u64, u64)| {
            std::fs::write(partial, b"half").unwrap();
            Err(cancelled.to_owned())
        };
        assert_eq!(download(&STANDARD, &dir, &cancel, &mut failing, &mut |_| {}), Err(CANCELLED.to_owned()));
        assert!(dir.join(format!("{}.part", crate::catalog::MIGAN)).exists());
        assert!(!status(&STANDARD, &dir).installed);
        delete(&dir).unwrap();
    }
}
