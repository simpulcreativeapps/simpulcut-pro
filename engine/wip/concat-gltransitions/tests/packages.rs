// SPDX-License-Identifier: AGPL-3.0-or-later
//! Every port held to the catalogue's own rules.

use std::collections::BTreeSet;

use concat_effects::{Catalogue, Kind, Package};
use concat_gltransitions::{CATEGORIES, PORTED, packages_dir};

#[test]
fn every_port_loads_as_the_catalogue_loads_it() {
    // Manifest, knobs, and the WGSL stitched into the host's prelude, parsed
    // and validated by naga: a broken port is a load error here, not a black
    // cut on a phone.
    let mut failures = Vec::new();
    for port in PORTED {
        let folder = packages_dir().join(port.id);
        match Package::from_folder(&folder) {
            Ok(package) => {
                assert_eq!(package.id(), port.id);
                assert_eq!(package.kind(), Kind::Transition, "{}", port.id);
                assert!(package.transition().is_some(), "{}: no shader", port.id);
            }
            Err(error) => failures.push(format!("{}: {error}", port.id)),
        }
    }
    assert!(failures.is_empty(), "\n{}", failures.join("\n"));
}

#[test]
fn no_port_takes_a_built_in_name() {
    let builtin = Catalogue::builtin();
    for port in PORTED {
        let problems = Package::check_folder(&packages_dir().join(port.id), builtin);
        assert!(problems.is_empty(), "{}: {problems:?}", port.id);
    }
}

#[test]
fn the_registry_matches_the_folders() {
    let folders: BTreeSet<String> = std::fs::read_dir(packages_dir())
        .expect("packages/")
        .filter_map(|e| e.ok())
        .filter(|e| e.path().join("effect.toml").is_file())
        .map(|e| e.file_name().to_string_lossy().into_owned())
        .collect();
    let listed: BTreeSet<String> = PORTED.iter().map(|p| p.id.to_owned()).collect();
    assert_eq!(folders, listed);
    assert!(PORTED.len() >= 40, "{} ports", PORTED.len());
}

#[test]
fn every_port_is_mit_and_names_its_author() {
    for port in PORTED {
        assert_eq!(port.licence.to_ascii_uppercase(), "MIT", "{}", port.id);
        assert!(!port.author.trim().is_empty(), "{}", port.id);
        assert!(CATEGORIES.contains(&port.category), "{}: {}", port.id, port.category);
        let wgsl = std::fs::read_to_string(packages_dir().join(port.id).join("effect.wgsl")).unwrap();
        assert!(wgsl.contains("Licence: MIT"), "{}: no licence line", port.id);
        assert!(wgsl.contains(port.author), "{}: no author line", port.id);
    }
}

#[test]
fn ids_names_and_orders_are_unique() {
    let ids: BTreeSet<_> = PORTED.iter().map(|p| p.id).collect();
    let names: BTreeSet<_> = PORTED.iter().map(|p| p.name).collect();
    assert_eq!(ids.len(), PORTED.len());
    assert_eq!(names.len(), PORTED.len());
    let builtin_names: BTreeSet<String> = Catalogue::builtin()
        .of_kind(Kind::Transition)
        .map(|p| p.manifest.effect.name.to_lowercase())
        .collect();
    for port in PORTED {
        assert!(
            !builtin_names.contains(&port.name.to_lowercase()),
            "{}: `{}` is already a built-in transition's name",
            port.id,
            port.name
        );
    }
}

/// The ends of every cut drawn by the real compositor: progress 0 is the
/// outgoing picture and 1 the incoming one. Needs a GPU adapter; a software
/// one (lavapipe) is enough.
#[test]
fn every_port_starts_on_the_outgoing_picture_and_ends_on_the_incoming() {
    let Some(mut gpu) = concat_render::gpu::WgpuCompositor::new() else {
        eprintln!("no GPU adapter; the probes are skipped");
        return;
    };
    let mut failures = Vec::new();
    let mut probed = 0;
    for port in PORTED {
        let package = Package::from_folder(&packages_dir().join(port.id)).expect("loads");
        for (n, probe) in package.probes.iter().enumerate() {
            let cut = package.probe_transition(probe).expect("a transition probe");
            let got = gpu
                .probe_transition(&cut, probe.input, probe.to.unwrap_or_default(), 32, 0.0)
                .expect("reads back");
            probed += 1;
            if let Err(error) = probe.check(got) {
                failures.push(format!("{}: {}\n  {error}", port.id, probe.label(n)));
            }
        }
    }
    eprintln!("{probed} probes");
    assert!(failures.is_empty(), "\n{}", failures.join("\n"));
}
