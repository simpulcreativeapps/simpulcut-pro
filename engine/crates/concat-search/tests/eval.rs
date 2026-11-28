//! How well search finds things, with the real bundled model, on the app's
//! real catalogues (copied into `fixtures/`): Indonesian, English, typos,
//! related words, other languages, and nonsense that must find nothing.
//!
//! Each case names the ids any one of which must be in the first three.

use concat_search::{Index, Item};

fn tools() -> Index {
    let items = include_str!("fixtures/tools.tsv")
        .lines()
        .filter(|l| !l.is_empty())
        .map(|l| {
            let mut f = l.split('\t');
            let id = f.next().unwrap_or("").to_owned();
            let name = f.next().unwrap_or("").to_owned();
            let tags = f.next().unwrap_or("").split('|').filter(|s| !s.is_empty()).map(str::to_owned).collect();
            Item { id, name, tags, description: String::new() }
        })
        .collect();
    Index::build(items)
}

fn sfx() -> Index {
    let items = include_str!("fixtures/sfx.tsv")
        .lines()
        .filter(|l| !l.is_empty())
        .map(|l| {
            let mut f = l.split('\t');
            let name = f.next().unwrap_or("").to_owned();
            let category = f.next().unwrap_or("").to_owned();
            let tags = f.next().unwrap_or("").to_owned();
            Item { id: name.clone(), name, tags: vec![category], description: tags }
        })
        .collect();
    Index::build(items)
}

#[allow(dead_code)]
fn packages(kind: &str) -> Index {
    let items = include_str!("fixtures/packages.tsv")
        .lines()
        .filter(|l| !l.is_empty())
        .filter_map(|l| {
            let f: Vec<&str> = l.split('\t').collect();
            (f.len() >= 5 && f[2] == kind).then(|| Item {
                id: f[0].to_owned(),
                name: f[1].to_owned(),
                tags: vec![f[3].to_owned()],
                description: f[4].to_owned(),
            })
        })
        .collect();
    Index::build(items)
}

fn packages_all() -> Index {
    let items = include_str!("fixtures/packages.tsv").lines().filter(|l| !l.is_empty()).filter_map(|l| {
        let f: Vec<&str> = l.split('\t').collect();
        (f.len() >= 5 && f[2] != "audio").then(|| Item { id: f[0].to_owned(), name: f[1].to_owned(), tags: vec![f[3].to_owned()], description: f[4].to_owned() })
    }).collect();
    Index::build(items)
}

/// (query, ids any of which must be in the top three); an empty list means
/// the query must find nothing at all.
fn score(name: &str, index: &Index, cases: &[(&str, &[&str])]) -> f32 {
    let mut ok = 0;
    for (query, want) in cases {
        let hits = index.query(query, 10);
        let top: Vec<&str> = hits.iter().take(3).map(|h| h.id.as_str()).collect();
        let pass = if want.is_empty() { hits.is_empty() } else { want.iter().any(|w| top.contains(w)) };
        if pass {
            ok += 1;
        } else {
            eprintln!("{name}: MISS {query:?} want {want:?} got {:?}", hits.iter().take(5).map(|h| (h.id.as_str(), h.reason.name(), h.score)).collect::<Vec<_>>());
        }
    }
    let rate = ok as f32 / cases.len() as f32;
    eprintln!("{name}: {ok}/{} in the top 3 ({:.0}%)", cases.len(), rate * 100.0);
    rate
}

#[test]
fn tools_are_found_by_meaning_typos_and_any_language() {
    let cases: &[(&str, &[&str])] = &[
        ("hapus latar", &["removebg", "autoremove"]),
        ("hapus latr", &["removebg", "autoremove"]),
        ("remove background", &["removebg", "autoremove"]),
        ("quitar fondo", &["removebg", "autoremove"]),
        ("kecepatan", &["speed", "normal", "curve", "speedramp"]),
        ("speeed", &["speed"]),
        ("slow motion", &["speed", "curve", "speedramp"]),
        ("teks", &["addtext", "text"]),
        ("subtitle", &["autocaptions", "captions"]),
        ("subtitel otomatis", &["autocaptions", "captions"]),
        ("potong", &["split", "crop", "autocut"]),
        ("crop", &["crop"]),
        ("putar video", &["rotate"]),
        ("cermin", &["mirror"]),
        ("musik", &["audio", "sounds"]),
        ("suara latar", &["audio", "sounds"]),
        ("hapus objek", &["magiceraser"]),
        ("penghapus", &["magiceraser"]),
        ("blur wajah", &["autoblur"]),
        ("sensor plat nomor", &["autoblur"]),
        ("pilih objek", &["selectobject"]),
        ("stabilkan", &["stabilize"]),
        ("goyang", &["stabilize"]),
        ("hilangkan noise", &["noise"]),
        ("suara jernih", &["studiosound", "enhance", "noise"]),
        ("terjemah suara", &["dub"]),
        ("hapus eh em", &["removefillers"]),
        ("pisah vokal", &["splitvocals", "isolate"]),
        ("volume", &["volume"]),
        ("xqzv blorp", &[]),
    ];
    assert!(score("tools", &tools(), cases) >= 0.9);
}

#[test]
fn sound_effects_are_found_by_meaning_typos_and_any_language() {
    let cases: &[(&str, &[&str])] = &[
        ("ledakan", &["Boom", "Impact"]),
        ("ledakn", &["Boom", "Impact"]),
        ("explosion", &["Boom", "Impact"]),
        ("explosión", &["Boom", "Impact"]),
        ("suara wus", &["Whoosh", "Swish", "Swoosh down"]),
        ("wusss", &["Whoosh", "Swish", "Swoosh down"]),
        ("bel pintu", &["Doorbell"]),
        ("detak jantung", &["Heartbeat"]),
        ("jam berdetak", &["Tick tock"]),
        ("tetesan air", &["Water drop", "Bubble"]),
        ("kamera", &["Shutter"]),
        ("foto jepret", &["Shutter"]),
        ("koin", &["Coin"]),
        ("uang", &["Coin"]),
        ("salah", &["Error"]),
        ("berhasil", &["Success"]),
        ("notifikasi", &["Notify", "Ding"]),
        ("ketik", &["Typewriter", "Click"]),
        ("lucu kartun", &["Boing", "Slide whistle"]),
        ("listrik", &["Zap"]),
        ("angin", &["Wind"]),
        ("klik", &["Click"]),
        ("ding", &["Ding"]),
        ("zzkkxq vvbn", &[]),
    ];
    assert!(score("sfx", &sfx(), cases) >= 0.9);
}

#[test]
fn effects_and_transitions_are_found_by_meaning() {
    let effects: &[(&str, &[&str])] = &[
        ("glitch", &["concat.glitch", "capcraft.glitch"]),
        ("rusak digital", &["concat.glitch", "capcraft.glitch"]),
        ("hitam putih", &["concat.mono", "capcraft.bw", "concat.grayscale"]),
        ("blur", &["concat.blur", "capcraft.blur"]),
        ("buram", &["concat.blur", "capcraft.blur"]),
        ("zzkkq", &[]),
    ];
    let _ = effects;
    // ids differ between builds of the catalogue: check by name instead
    let index = packages_all();
    let names = include_str!("fixtures/packages.tsv");
    let named = |q: &str, want: &[&str]| -> bool {
        let hits = index.query(q, 10);
        let top: Vec<String> = hits.iter().take(3).map(|h| {
            names.lines().find(|l| l.starts_with(&format!("{}\t", h.id))).and_then(|l| l.split('\t').nth(1)).unwrap_or("").to_lowercase()
        }).collect();
        if want.is_empty() { return hits.is_empty(); }
        let ok = want.iter().any(|w| top.iter().any(|t| t.contains(w)));
        if !ok { eprintln!("effects: MISS {q:?} want {want:?} got {top:?}"); }
        ok
    };
    let cases: &[(&str, &[&str])] = &[
        ("glitch", &["glitch"]),
        ("glich", &["glitch"]),
        ("efek rusak digital", &["glitch", "vhs", "noise", "rgb"]),
        ("hitam putih", &["black", "mono", "gray", "noir"]),
        ("blur", &["blur"]),
        ("buram", &["blur"]),
        ("hujan", &["rain"]),
        ("salju", &["snow"]),
        ("kilau", &["glow", "sparkle", "shine", "glitter", "twinkle"]),
        ("film lama", &["film", "vhs", "old", "vintage", "retro"]),
        ("getar", &["shake", "vibrat", "jitter"]),
        ("zzkkq", &[]),
    ];
    let ok = cases.iter().filter(|(q, w)| named(q, w)).count();
    eprintln!("effects: {ok}/{} in the top 3", cases.len());
    assert!(ok as f32 / cases.len() as f32 >= 0.8);
}

#[test]
#[ignore]
fn print_meaning_scores() {
    let m = concat_search::embedder().unwrap();
    let pairs = [
        ("ledakan", "Boom. Booms. boom explosion blast bass hit bang"), ("ledakan", "Boom"), ("ledakan", "explosion"),
        ("suara wus", "Whoosh. Swooshes. whoosh swoosh swish air pass fast movement transition sweep"),
        ("detak jantung", "Heartbeat"), ("detak jantung", "heartbeat heart beat pulse"), ("salah", "Error. Game. error wrong fail buzzer"),
        ("buram", "Blur"), ("api", "Fire"), ("hitam putih", "Black and white"),
        ("qwrtpz", "Boom"), ("qwrtpz", "Heartbeat"), ("zzkkq", "Blur"), ("xqzv blorp", "Speed"),
    ];
    for (a, b) in pairs {
        let c = concat_search::embed_cosine(m, a, b);
        eprintln!("{a:?} ~ {b:?}: {c:.3}");
    }
}
