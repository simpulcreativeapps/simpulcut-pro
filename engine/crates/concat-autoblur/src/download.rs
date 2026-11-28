// SPDX-License-Identifier: AGPL-3.0-or-later

//! Getting a pack onto the phone, seeing whether it is there, taking it
//! off: the loop concat-clip and concat-erase run around the engine's
//! `concat_host::models::fetch` (which streams to `.part`, resumes, tries
//! the mirrors, checks the SHA-256 and honours the cancel flag).

use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};

use crate::catalog::{PackFile, PackInfo};

/// `concat_host::models::fetch`'s shape: file id, upstream URL, partial
/// path, expected size, SHA-256, cancel flag, the message a cancel fails
/// with, progress(received, total).
pub type Fetch<'a> = dyn FnMut(&str, &str, &Path, u64, &str, &AtomicBool, &str, &mut dyn FnMut(u64, u64)) -> Result<(u64, u64), String>
    + 'a;

/// What a cancel fails with.
pub const CANCELLED: &str = "download cancelled";

/// Fetches every file of `pack` missing from `dir`.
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
        std::fs::rename(&partial, &target).map_err(|error| format!("could not finish {}: {error}", target.display()))?;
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
    /// What the folder holds, in bytes.
    pub bytes: u64,
}

/// The state of `pack` in `dir`.
pub fn status(pack: &PackInfo, dir: &Path) -> Status {
    let installed = pack.files.iter().all(|file| whole(dir, file));
    let bytes = std::fs::read_dir(dir)
        .map(|entries| entries.flatten().filter_map(|e| e.metadata().ok()).filter(|m| m.is_file()).map(|m| m.len()).sum())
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

fn whole(dir: &Path, file: &PackFile) -> bool {
    std::fs::metadata(dir.join(file.name)).is_ok_and(|meta| meta.is_file() && meta.len() == file.bytes)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn it_fetches_what_is_missing_then_reports_installed_and_deletes() {
        let pack = crate::catalog::pack();
        let dir = std::env::temp_dir().join(format!("{}-dl-{}", pack.folder, std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let calls = std::cell::Cell::new(0usize);
        let mut fetch = |_: &str, url: &str, partial: &Path, bytes: u64, sha: &str, _: &AtomicBool, _: &str, p: &mut dyn FnMut(u64, u64)| {
            assert!(url.starts_with("https://"));
            assert_eq!(sha.len(), 64);
            calls.set(calls.get() + 1);
            let f = std::fs::File::create(partial).map_err(|e| e.to_string())?;
            f.set_len(bytes).map_err(|e| e.to_string())?;
            p(bytes, bytes);
            Ok((bytes, bytes))
        };
        let cancel = AtomicBool::new(false);
        let mut last = 0.0;
        download(pack, &dir, &cancel, &mut fetch, &mut |s| last = s).unwrap();
        assert_eq!(last, 1.0);
        assert!(status(pack, &dir).installed);
        download(pack, &dir, &cancel, &mut fetch, &mut |_| {}).unwrap();
        assert_eq!(calls.get(), pack.files.len(), "nothing fetched twice");
        delete(&dir).unwrap();
        assert!(!status(pack, &dir).installed);
        let cancelled = AtomicBool::new(true);
        assert_eq!(download(pack, &dir, &cancelled, &mut fetch, &mut |_| {}).unwrap_err(), CANCELLED);
        let _ = std::fs::remove_dir_all(&dir);
    }
}
