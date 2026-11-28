// SPDX-License-Identifier: AGPL-3.0-or-later

//! The whole path on a real model: `ASSIST_MODEL_DIR` names a folder with
//! `model.onnx` and `tokenizer.json`. Ignored without one:
//! `ASSIST_MODEL_DIR=~/llm-test/q06 cargo test -p concat-assist -- --ignored --nocapture`

use std::sync::atomic::AtomicBool;
use std::time::{Duration, Instant};

use concat_assist::plan::{self, ClipInfo, Context};
use concat_assist::Llm;

#[test]
#[ignore]
fn plans_from_indonesian_and_english() {
    let Ok(dir) = std::env::var("ASSIST_MODEL_DIR") else {
        return;
    };
    let started = Instant::now();
    let mut llm = Llm::load(std::path::Path::new(&dir), 4).expect("model loads");
    println!("loaded in {:?}", started.elapsed());
    let clip = |id: &str, kind: &str, start: f64, duration: f64, main: bool| ClipInfo {
        id: id.to_owned(),
        kind: kind.to_owned(),
        start,
        duration,
        main,
        label: String::new(),
    };
    let context = Context {
        clips: vec![
            clip("c1", "video", 0.0, 4.0, true),
            clip("c2", "video", 4.0, 6.0, true),
            clip("c3", "image", 10.0, 3.0, true),
            clip("c4", "audio", 0.0, 13.0, false),
        ],
        selected: Some("c2".to_owned()),
        playhead: 5.0,
        total: 13.0,
    };
    for request in [
        "buat klip kedua jadi slow motion, kecilkan suara musik jadi 30%, dan tambahkan tulisan Liburan ke Bali di awal",
        "make the photo brighter and fade out the music at the end",
        "hapus klip 1",
    ] {
        let started = Instant::now();
        let cancel = AtomicBool::new(false);
        let (answer, stop) = llm
            .generate(
                &plan::prompt(&context, request),
                concat_assist::MAX_ANSWER_TOKENS,
                &cancel,
                Instant::now() + Duration::from_secs(120),
                &mut |text| plan::is_complete(text),
            )
            .expect("generates");
        println!("  stats (prompt tokens, prefill, made, decode): {:?}", llm.last_stats);
        let checked = plan::parse(&answer, &context);
        let indonesian = plan::is_indonesian(request);
        println!("\n> {request}\n  ({:?}, {stop:?}) {}{answer}", started.elapsed(), plan::PREFILL);
        for (index, step) in checked.steps.iter().enumerate() {
            println!("  {}. {}", index + 1, plan::describe(step, &context, indonesian));
        }
        for skipped in &checked.skipped {
            println!("  skipped: {skipped}");
        }
        assert!(!checked.steps.is_empty(), "a plan for {request:?}");
    }
}
