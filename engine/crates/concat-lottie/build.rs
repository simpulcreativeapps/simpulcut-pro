// SPDX-License-Identifier: AGPL-3.0-or-later
//! With the `thorvg` feature: compiles ThorVG (MIT) from source with the
//! `cc` crate - the CPU engine, the Lottie and TrueType loaders and the C
//! binding, nothing else - so the same build works for the host and, under
//! cargo-ndk, for Android, with no meson in the way. The source is ThorVG
//! v1.1.4, found at `$THORVG_DIR`; `tools/fetch_thorvg.sh` downloads and
//! checks it.

fn main() {
    println!("cargo:rerun-if-changed=build.rs");
    println!("cargo:rerun-if-env-changed=THORVG_DIR");
    if std::env::var_os("CARGO_FEATURE_THORVG").is_none() {
        return;
    }
    build_thorvg();
}

#[cfg(not(feature = "thorvg"))]
fn build_thorvg() {}

#[cfg(feature = "thorvg")]
fn build_thorvg() {
    use std::path::{Path, PathBuf};

    // The vendored copy (engine/third_party, see tools/fetch_thorvg.sh),
    // unless THORVG_DIR points somewhere else.
    let root = std::env::var_os("THORVG_DIR").map(PathBuf::from).unwrap_or_else(|| {
        PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap()).join("../../third_party/thorvg-1.1.4")
    });
    let version = std::fs::read_to_string(root.join("meson.build")).expect("meson.build in THORVG_DIR");
    assert!(version.contains("version : '1.1.4'"), "THORVG_DIR is not ThorVG 1.1.4");

    let out = PathBuf::from(std::env::var("OUT_DIR").unwrap());
    std::fs::write(
        out.join("config.h"),
        "#define THORVG_VERSION_STRING \"1.1.4\"\n\
         #define THORVG_THREAD_SUPPORT 1\n\
         #define THORVG_CPU_ENGINE_SUPPORT 1\n\
         #define THORVG_PARTIAL_RENDER_SUPPORT 1\n\
         #define THORVG_LOTTIE_LOADER_SUPPORT 1\n\
         #define THORVG_SFNT_LOADER_SUPPORT 1\n\
         #define THORVG_TTF_LOADER_SUPPORT 1\n\
         #define THORVG_CAPI_BINDING_SUPPORT 1\n\
         #define THORVG_FILE_IO_SUPPORT 1\n\
         #define WIN32_LEAN_AND_MEAN 1\n",
    )
    .unwrap();

    let cpp_in = |dir: &str, skip: &[&str]| -> Vec<PathBuf> {
        let dir = root.join(dir);
        let mut files: Vec<PathBuf> = std::fs::read_dir(&dir)
            .unwrap_or_else(|e| panic!("{}: {e}", dir.display()))
            .filter_map(|e| e.ok().map(|e| e.path()))
            .filter(|p| p.extension().is_some_and(|x| x == "cpp"))
            .filter(|p| !skip.iter().any(|s| p.file_name().is_some_and(|n| n == *s)))
            .collect();
        files.sort();
        files
    };
    let mut sources = Vec::new();
    sources.extend(cpp_in("src/common", &[]));
    sources.extend(cpp_in("src/renderer", &[]));
    // the SIMD rasteriser is built apart with its own flags upstream; off here
    sources.extend(cpp_in("src/renderer/cpu_engine", &["tvgSwRasterSimd.cpp"]));
    sources.extend(cpp_in("src/modules/raw", &[]));
    sources.extend(cpp_in("src/modules/sfnt", &["tvgOtfReader.cpp"]));
    sources.extend(cpp_in("src/modules/lottie", &[]));
    sources.extend(cpp_in("src/bindings/capi", &[]));

    let includes: Vec<PathBuf> = [
        "inc",
        "src/common",
        "src/renderer",
        "src/renderer/cpu_engine",
        "src/modules",
        "src/modules/raw",
        "src/modules/sfnt",
        "src/modules/lottie",
        "src/bindings/capi",
    ]
    .iter()
    .map(|d| root.join(d))
    .collect();

    let mut build = cc::Build::new();
    build
        .cpp(true)
        .std("c++14")
        .files(&sources)
        .include(&out)
        .includes(&includes)
        .define("TVG_STATIC", None)
        .flag_if_supported("-fno-exceptions")
        .flag_if_supported("-fno-rtti")
        .flag_if_supported("-fno-math-errno")
        .flag_if_supported("-Wno-unknown-pragmas")
        .flag_if_supported("-Wno-unused-parameter")
        .flag_if_supported("-Wno-sign-compare")
        .flag_if_supported("-fvisibility=hidden")
        .warnings(false)
        .opt_level(3);
    build.compile("thorvg");
    for path in &sources {
        println!("cargo:rerun-if-changed={}", Path::new(path).display());
    }
}
