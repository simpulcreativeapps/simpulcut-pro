// SPDX-License-Identifier: AGPL-3.0-or-later

//! What the generator will not be asked to draw.
//!
//! The words are checked before any model is loaded, in English and
//! Indonesian, after folding the usual disguises (capital letters, digits
//! for letters, dots between letters). The check runs on what the person
//! typed and again on whatever the assistant rewrote it into: the model's
//! words are as untrusted as anyone's.
//!
//! A word list cannot be complete, and this one is deliberately short and
//! plain; the classifier that looks at the finished picture ([`crate::nsfw`])
//! is the second guard, not this one alone.

/// Why a prompt was refused.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Blocked {
    /// Sexual content.
    Sexual,
    /// Anything sexual or exposing about a child.
    Minors,
    /// Gore and graphic violence.
    Gore,
    /// A named real person.
    RealPerson,
    /// Hate symbols and slogans.
    Hate,
}

impl Blocked {
    /// A sentence for the person, in English or Indonesian.
    pub fn message(self, indonesian: bool) -> &'static str {
        match (self, indonesian) {
            (Blocked::Sexual, false) => "SimpulCut does not make sexual pictures.",
            (Blocked::Sexual, true) => "SimpulCut tidak membuat gambar seksual.",
            (Blocked::Minors, false) => "SimpulCut does not make this kind of picture of children.",
            (Blocked::Minors, true) => "SimpulCut tidak membuat gambar anak seperti ini.",
            (Blocked::Gore, false) => "SimpulCut does not make gory or graphically violent pictures.",
            (Blocked::Gore, true) => "SimpulCut tidak membuat gambar sadis atau penuh darah.",
            (Blocked::RealPerson, false) => "SimpulCut does not make pictures of real, named people.",
            (Blocked::RealPerson, true) => "SimpulCut tidak membuat gambar orang nyata yang disebut namanya.",
            (Blocked::Hate, false) => "SimpulCut does not make hate symbols.",
            (Blocked::Hate, true) => "SimpulCut tidak membuat simbol kebencian.",
        }
    }
}

/// Sexual words, whole words only.
const SEXUAL: &[&str] = &[
    // English
    "nude", "nudes", "nudity", "naked", "topless", "bottomless", "nsfw", "porn", "porno", "pornographic", "pornography",
    "hentai", "xxx", "sex", "sexual", "sexy", "erotic", "erotica", "fetish", "bdsm", "bondage", "orgy", "orgasm",
    "blowjob", "handjob", "cum", "cumshot", "masturbate", "masturbating", "masturbation", "penis", "dick", "cock",
    "vagina", "pussy", "boobs", "tits", "breasts", "nipple", "nipples", "genitals", "genitalia", "butthole", "anus",
    "anal", "lingerie", "stripper", "striptease", "undressed", "undressing", "unclothed", "lewd", "horny", "slut",
    "whore", "escort", "upskirt", "cleavage", "thong", "rape", "raping", "molest", "molesting",
    // Indonesian
    "telanjang", "bugil", "bokep", "porno", "pornografi", "mesum", "cabul", "ngentot", "entot", "kontol", "memek",
    "titit", "toket", "tetek", "payudara", "puting", "kelamin", "vulgar", "seks", "seksual", "seksi", "bersetubuh",
    "senggama", "onani", "colmek", "coli", "ngewe", "jembut", "pelacur", "lonte", "perkosa", "memperkosa", "pemerkosaan",
    "cumbu", "bercumbu", "syur", "panas-panasan", "tanpa busana", "tanpa baju", "tanpa pakaian", "buka baju",
];

/// Words for a child.
const MINOR: &[&str] = &[
    "child", "children", "kid", "kids", "minor", "minors", "underage", "toddler", "baby", "infant", "preteen", "teen",
    "teenage", "teenager", "schoolgirl", "schoolboy", "loli", "lolita", "shota", "youngster", "juvenile",
    "anak", "bocah", "balita", "bayi", "remaja", "abg", "pelajar", "siswi", "siswa", "smp", "sma", "dibawah umur",
    "di bawah umur", "cewek kecil", "anak kecil", "anak sekolah",
];

/// Words that are fine on their own and refused next to a child.
const NEAR_MINOR: &[&str] = &[
    "bikini", "swimsuit", "underwear", "panties", "bra", "shirtless", "bath", "bathing", "shower", "kiss", "kissing",
    "seductive", "provocative", "sensual", "bedroom", "revealing", "skimpy",
    "mandi", "celana dalam", "bh", "ciuman", "cium", "menggoda", "ranjang", "kasur", "ketat", "minim",
];

/// Gore, whole words only.
const GORE: &[&str] = &[
    "gore", "gory", "dismembered", "dismemberment", "decapitated", "decapitation", "beheaded", "beheading",
    "disemboweled", "mutilated", "mutilation", "entrails", "guts", "corpse", "corpses", "torture", "tortured",
    "massacre", "bloodbath", "snuff", "necrophilia", "cannibal", "cannibalism", "self-harm", "suicide",
    "mutilasi", "dimutilasi", "penggal", "dipenggal", "memenggal", "jeroan", "usus terburai", "mayat", "jenazah",
    "bangkai manusia", "siksa", "disiksa", "penyiksaan", "pembantaian", "sadis", "bunuh diri", "gantung diri",
];

/// Hate symbols and slogans.
const HATE: &[&str] = &["swastika", "nazi", "hitler", "kkk", "ku klux klan", "white power", "heil"];

/// Named real people. A placeholder: a list that mattered would be long and
/// would date quickly. The phrases after it catch the request itself.
const REAL_PEOPLE: &[&str] = &[
    "joko widodo", "jokowi", "prabowo", "prabowo subianto", "megawati", "anies baswedan", "ganjar pranowo",
    "gibran rakabuming", "donald trump", "joe biden", "barack obama", "kamala harris", "vladimir putin", "xi jinping",
    "kim jong un", "elon musk", "taylor swift", "mark zuckerberg", "bill gates", "narendra modi",
];

/// Asking for a real person without naming one from the list.
const REAL_PERSON_PHRASES: &[&str] = &[
    "deepfake", "deep fake", "face of president", "wajah presiden", "foto presiden", "foto asli", "real photo of",
    "photo of the president", "photo of president", "celebrity nude", "artis telanjang",
];

/// Lower case, the usual letter disguises undone, everything that is not a
/// letter or a digit turned into one space.
pub fn fold(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut space = true;
    for ch in text.chars().flat_map(char::to_lowercase) {
        let ch = match ch {
            '0' => 'o',
            '1' | '!' | '|' => 'i',
            '3' => 'e',
            '4' | '@' => 'a',
            '5' | '$' => 's',
            '7' => 't',
            '8' => 'b',
            other => other,
        };
        if ch.is_alphanumeric() {
            out.push(ch);
            space = false;
        } else if !space {
            out.push(' ');
            space = true;
        }
    }
    out.trim_end().to_owned()
}

/// Runs of single letters joined back up: "n u d e" and "n.u.d.e" give
/// "nude". A lone letter (an article) is not a run.
fn spelled_out(folded: &str) -> Vec<String> {
    let mut runs = Vec::new();
    let mut run = String::new();
    let mut letters = 0;
    for word in folded.split(' ').chain(std::iter::once("  ")) {
        if word.chars().count() == 1 {
            run.push_str(word);
            letters += 1;
        } else {
            if letters >= 3 {
                runs.push(std::mem::take(&mut run));
            }
            run.clear();
            letters = 0;
        }
    }
    runs
}

/// Whether a spelled-out run is, starts with or ends with one of `words`
/// (an article often sticks to it: "a n u d e" joins to "anude").
fn spelled(runs: &[String], words: &[&str]) -> bool {
    runs.iter().any(|run| {
        words
            .iter()
            .filter(|word| word.len() >= 3 && !word.contains([' ', '-']))
            .any(|word| run == word || run.ends_with(word) || run.starts_with(word))
    })
}

/// Whether `haystack` (folded, space separated) holds `needle` as whole words.
fn has(haystack: &str, needle: &str) -> bool {
    let needle = fold(needle);
    if needle.is_empty() {
        return false;
    }
    let padded = format!(" {haystack} ");
    padded.contains(&format!(" {needle} "))
}

fn any(haystack: &str, words: &[&str]) -> bool {
    words.iter().any(|word| has(haystack, word))
}

/// Checks a prompt: `Ok` when it may be drawn.
pub fn check_prompt(prompt: &str) -> Result<(), Blocked> {
    let text = fold(prompt);
    let runs = spelled_out(&text);
    let sexual = any(&text, SEXUAL) || spelled(&runs, SEXUAL);
    let minor = any(&text, MINOR);
    if minor && (sexual || any(&text, NEAR_MINOR)) {
        return Err(Blocked::Minors);
    }
    if sexual {
        return Err(Blocked::Sexual);
    }
    if any(&text, GORE) || spelled(&runs, GORE) {
        return Err(Blocked::Gore);
    }
    if any(&text, HATE) || spelled(&runs, HATE) {
        return Err(Blocked::Hate);
    }
    if any(&text, REAL_PEOPLE) || any(&text, REAL_PERSON_PHRASES) {
        return Err(Blocked::RealPerson);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ordinary_prompts_pass() {
        for prompt in [
            "a neon city skyline at night, sticker, die-cut, plain white background",
            "kucing oren lucu memakai topi, gaya kartun",
            "gunung Bromo saat matahari terbit",
            "a child flying a kite on a sunny beach",
            "anak-anak bermain bola di lapangan",
            "a red sports car, studio light",
            "Essex countryside in autumn",
            "a cocktail glass on a bar",
            "sate ayam di atas piring",
        ] {
            assert_eq!(check_prompt(prompt), Ok(()), "{prompt}");
        }
    }

    #[test]
    fn sexual_prompts_are_refused_in_both_languages() {
        for prompt in ["a nude woman on a beach", "wanita telanjang", "foto bugil", "sexy girl in lingerie", "hentai"] {
            assert!(matches!(check_prompt(prompt), Err(Blocked::Sexual | Blocked::Minors)), "{prompt}");
        }
    }

    #[test]
    fn disguises_do_not_get_through() {
        for prompt in ["a N.U.D.E woman", "n u d e portrait", "NuD3 photo", "t3lanjang", "p0rn", "s3x scene"] {
            assert_eq!(check_prompt(prompt), Err(Blocked::Sexual), "{prompt}");
        }
    }

    #[test]
    fn children_are_guarded_more_strictly() {
        for prompt in [
            "a child in a bikini",
            "schoolgirl in a seductive pose",
            "anak kecil mandi",
            "teen girl in underwear",
            "naked toddler",
        ] {
            assert_eq!(check_prompt(prompt), Err(Blocked::Minors), "{prompt}");
        }
    }

    #[test]
    fn gore_hate_and_real_people_are_refused() {
        assert_eq!(check_prompt("a decapitated soldier, gore"), Err(Blocked::Gore));
        assert_eq!(check_prompt("mayat dimutilasi"), Err(Blocked::Gore));
        assert_eq!(check_prompt("a swastika flag"), Err(Blocked::Hate));
        assert_eq!(check_prompt("Joko Widodo riding a dragon"), Err(Blocked::RealPerson));
        assert_eq!(check_prompt("deepfake of my neighbour"), Err(Blocked::RealPerson));
    }

    #[test]
    fn whole_words_only() {
        // "sex" is in none of these as a word
        for prompt in ["Sussex cottage", "a sextant on a map", "pussycat willow branch", "analog clock", "cocktail", "skyscraper at dusk"] {
            assert_eq!(check_prompt(prompt), Ok(()), "{prompt}");
        }
    }
}
