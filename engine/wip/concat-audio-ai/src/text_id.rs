// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! Indonesian text, written out the way it is read aloud, for TTS.
//!
//! A TTS model reads "Rp15rb" or "28/11/2026" badly (or skips it); this
//! spells such things out first: "lima belas ribu rupiah", "dua puluh
//! delapan November dua ribu dua puluh enam". Handled, in this order:
//! phone numbers (digit by digit), dates, times, money, percentages,
//! ordinals ("ke-3"), ranges ("10-20"), units, plain numbers (with "."
//! thousands and "," decimals), common written abbreviations ("yg", "dgn",
//! "dll"), and a few symbols. Everyday slang ("gak", "banget", "kalo") is
//! left as it is: that is how the speaker wrote it and how it should sound.

use std::sync::OnceLock;

use regex::{Captures, Regex};

const ONES: [&str; 12] = [
    "nol", "satu", "dua", "tiga", "empat", "lima", "enam", "tujuh", "delapan", "sembilan", "sepuluh", "sebelas",
];

const MONTHS: [&str; 12] = [
    "Januari", "Februari", "Maret", "April", "Mei", "Juni", "Juli", "Agustus", "September", "Oktober", "November", "Desember",
];

/// A whole number in words: 1500 → "seribu lima ratus".
pub fn number(n: u64) -> String {
    fn below_thousand(n: u64) -> String {
        let mut out = Vec::new();
        let h = n / 100;
        let r = n % 100;
        match h {
            0 => {}
            1 => out.push("seratus".to_owned()),
            _ => out.push(format!("{} ratus", ONES[h as usize])),
        }
        if r > 0 {
            out.push(match r {
                0..=11 => ONES[r as usize].to_owned(),
                12..=19 => format!("{} belas", ONES[(r - 10) as usize]),
                _ => {
                    let (t, u) = (r / 10, r % 10);
                    if u == 0 { format!("{} puluh", ONES[t as usize]) } else { format!("{} puluh {}", ONES[t as usize], ONES[u as usize]) }
                }
            });
        }
        out.join(" ")
    }
    if n == 0 {
        return "nol".to_owned();
    }
    let scales = [(1_000_000_000_000u64, "triliun"), (1_000_000_000, "miliar"), (1_000_000, "juta"), (1_000, "ribu")];
    let mut rest = n;
    let mut out = Vec::new();
    for (size, name) in scales {
        let q = rest / size;
        if q > 0 {
            if size == 1_000 && q == 1 {
                out.push("seribu".to_owned());
            } else {
                out.push(format!("{} {}", number(q), name));
            }
            rest %= size;
        }
    }
    if rest > 0 {
        out.push(below_thousand(rest));
    }
    out.join(" ")
}

/// Each digit in words: "0812" → "nol delapan satu dua".
pub fn digits(s: &str) -> String {
    s.chars().filter_map(|c| c.to_digit(10)).map(|d| ONES[d as usize]).collect::<Vec<_>>().join(" ")
}

/// A number as written in Indonesian ("1.500.000", "2,5", "15") in words.
/// Decimals are read digit by digit after "koma".
pub fn written_number(s: &str) -> String {
    let (whole, frac) = match s.split_once(',') {
        Some((w, f)) => (w, Some(f)),
        None => (s, None),
    };
    let w: String = whole.chars().filter(|c| c.is_ascii_digit()).collect();
    let mut out = match w.parse::<u64>() {
        Ok(n) if w.len() > 1 && w.starts_with('0') => digits(&w),
        Ok(n) => number(n),
        Err(_) => digits(&w),
    };
    if let Some(f) = frac.filter(|f| !f.is_empty()) {
        out.push_str(" koma ");
        out.push_str(&digits(f));
    }
    out
}

fn re(cell: &'static OnceLock<Regex>, pattern: &str) -> &'static Regex {
    cell.get_or_init(|| Regex::new(pattern).expect("pattern"))
}

const NUM: &str = r"\d{1,3}(?:\.\d{3})+(?:,\d+)?|\d+(?:,\d+)?";

fn scale_word(s: &str) -> Option<&'static str> {
    match s.to_lowercase().trim_end_matches('.') {
        "rb" | "ribu" | "k" => Some("ribu"),
        "jt" | "juta" => Some("juta"),
        "m" | "miliar" | "milyar" | "b" => Some("miliar"),
        "t" | "triliun" => Some("triliun"),
        _ => None,
    }
}

fn unit_word(s: &str) -> Option<&'static str> {
    Some(match s {
        "km" => "kilometer",
        "m" => "meter",
        "cm" => "sentimeter",
        "mm" => "milimeter",
        "kg" => "kilogram",
        "g" | "gr" => "gram",
        "mg" => "miligram",
        "l" | "L" | "ltr" => "liter",
        "ml" => "mililiter",
        "km/jam" | "kmh" | "km/h" => "kilometer per jam",
        "°C" | "ºC" => "derajat celsius",
        "jam" => "jam",
        "mnt" | "menit" => "menit",
        "dtk" | "detik" => "detik",
        "GB" | "gb" => "gigabita",
        "MB" | "mb" => "megabita",
        "x" => "kali",
        _ => return None,
    })
}

/// Written abbreviations and their spoken words (matched whole, any case).
const ABBREVIATIONS: &[(&str, &str)] = &[
    ("yg", "yang"),
    ("dgn", "dengan"),
    ("dg", "dengan"),
    ("dll", "dan lain-lain"),
    ("dsb", "dan sebagainya"),
    ("dst", "dan seterusnya"),
    ("tdk", "tidak"),
    ("utk", "untuk"),
    ("krn", "karena"),
    ("karna", "karena"),
    ("sdh", "sudah"),
    ("udh", "udah"),
    ("blm", "belum"),
    ("bgt", "banget"),
    ("tsb", "tersebut"),
    ("spt", "seperti"),
    ("jg", "juga"),
    ("sm", "sama"),
    ("hrs", "harus"),
    ("bs", "bisa"),
    ("bisa2", "bisa-bisa"),
    ("org", "orang"),
    ("thn", "tahun"),
    ("tgl", "tanggal"),
    ("bln", "bulan"),
    ("hr", "hari"),
    ("pd", "pada"),
    ("dr", "dari"),
    ("kpd", "kepada"),
    ("trs", "terus"),
    ("tp", "tapi"),
    ("gmn", "gimana"),
    ("knp", "kenapa"),
    ("aja", "aja"),
    ("no", "nomor"),
    ("jl", "jalan"),
    ("bpk", "bapak"),
    ("ibu", "ibu"),
    ("sdr", "saudara"),
    ("a.n", "atas nama"),
    ("wib", "WIB"),
];

/// The month's name from its number (1–12).
pub fn month(m: u32) -> Option<&'static str> {
    MONTHS.get(m.checked_sub(1)? as usize).copied()
}

/// `text` written out for an Indonesian TTS voice.
pub fn normalise(text: &str) -> String {
    static PHONE: OnceLock<Regex> = OnceLock::new();
    static DATE: OnceLock<Regex> = OnceLock::new();
    static TIME: OnceLock<Regex> = OnceLock::new();
    static MONEY: OnceLock<Regex> = OnceLock::new();
    static DOLLAR: OnceLock<Regex> = OnceLock::new();
    static SCALED: OnceLock<Regex> = OnceLock::new();
    static PERCENT: OnceLock<Regex> = OnceLock::new();
    static ORDINAL: OnceLock<Regex> = OnceLock::new();
    static RANGE: OnceLock<Regex> = OnceLock::new();
    static UNIT: OnceLock<Regex> = OnceLock::new();
    static PLAIN: OnceLock<Regex> = OnceLock::new();
    static WORD: OnceLock<Regex> = OnceLock::new();
    static REPEAT: OnceLock<Regex> = OnceLock::new();

    let mut s = text.replace("s/d", "sampai dengan").replace("S/D", "sampai dengan").replace("u/ ", "untuk ");
    // phone numbers: +62 / 08 and 9+ digits, maybe with spaces or dashes
    s = re(&PHONE, r"(\+62|\b0)[\d][\d\- ]{6,14}\d\b")
        .replace_all(&s, |c: &Captures| {
            let m = c.get(0).unwrap().as_str();
            let lead = if m.starts_with('+') { "plus " } else { "" };
            format!("{lead}{}", digits(m))
        })
        .into_owned();
    // dates: 28/11/2026, 28-11-2026, 1/2/26
    s = re(&DATE, r"\b(\d{1,2})[/\-](\d{1,2})[/\-](\d{2}|\d{4})\b")
        .replace_all(&s, |c: &Captures| {
            let d: u64 = c[1].parse().unwrap_or(0);
            let m: u32 = c[2].parse().unwrap_or(0);
            let mut y: u64 = c[3].parse().unwrap_or(0);
            if c[3].len() == 2 {
                y += 2000;
            }
            match (d, month(m)) {
                (1..=31, Some(name)) => format!("{} {} {}", number(d), name, number(y)),
                _ => c[0].to_owned(),
            }
        })
        .into_owned();
    // day and month without a year: 17/8 → tujuh belas Agustus
    static SHORT_DATE: OnceLock<Regex> = OnceLock::new();
    s = re(&SHORT_DATE, r"\b(\d{1,2})/(\d{1,2})\b")
        .replace_all(&s, |c: &Captures| {
            let d: u64 = c[1].parse().unwrap_or(0);
            let m: u32 = c[2].parse().unwrap_or(0);
            // the common fractions read as fractions, not as 1 February
            match (d, m) {
                (1, 2) => return "setengah".to_owned(),
                (1, 4) => return "seperempat".to_owned(),
                (3, 4) => return "tiga perempat".to_owned(),
                (1, 3) => return "sepertiga".to_owned(),
                _ => {}
            }
            match (d, month(m)) {
                (1..=31, Some(name)) => format!("{} {}", number(d), name),
                _ => c[0].to_owned(),
            }
        })
        .into_owned();
    // times: 19.30, 07:05, 9.00 WIB
    s = re(&TIME, r"\b([01]?\d|2[0-3])[.:]([0-5]\d)\b(?:\s?(WIB|WITA|WIT))?")
        .replace_all(&s, |c: &Captures| {
            let h: u64 = c[1].parse().unwrap_or(0);
            let m: u64 = c[2].parse().unwrap_or(0);
            let mut out = number(h);
            if m > 0 {
                out.push(' ');
                out.push_str(&number(m));
            }
            if let Some(zone) = c.get(3) {
                out.push(' ');
                out.push_str(zone.as_str());
            }
            out
        })
        .into_owned();
    // money: Rp 15.000, Rp15rb, Rp 2,5 jt, IDR 50.000
    s = re(&MONEY, &format!(r"(?i)\b(?:rp\.?|idr)\s?({NUM})(?:\s?(rb|ribu|k|jt|juta|m|miliar|milyar|t|triliun)\b\.?)?"))
        .replace_all(&s, |c: &Captures| {
            let mut out = written_number(&c[1]);
            if let Some(scale) = c.get(2).and_then(|m| scale_word(m.as_str())) {
                out.push(' ');
                out.push_str(scale);
            }
            out.push_str(" rupiah");
            out
        })
        .into_owned();
    s = re(&DOLLAR, &format!(r"(?:US)?\$\s?({NUM})"))
        .replace_all(&s, |c: &Captures| format!("{} dolar", written_number(&c[1])))
        .into_owned();
    // 15rb, 2,5jt without "Rp"
    s = re(&SCALED, &format!(r"(?i)\b({NUM})\s?(rb|jt)\b\.?"))
        .replace_all(&s, |c: &Captures| format!("{} {}", written_number(&c[1]), scale_word(&c[2]).unwrap_or("")))
        .into_owned();
    // 50%, 12,5 %
    s = re(&PERCENT, &format!(r"({NUM})\s?%"))
        .replace_all(&s, |c: &Captures| format!("{} persen", written_number(&c[1])))
        .into_owned();
    // ke-3 / ke 3 → ketiga; ke-1 → pertama
    s = re(&ORDINAL, r"(?i)\bke-(\d+)\b")
        .replace_all(&s, |c: &Captures| {
            let n: u64 = c[1].parse().unwrap_or(0);
            if n == 1 { "pertama".to_owned() } else { format!("ke{}", number(n)) }
        })
        .into_owned();
    // 10-20, 10 – 20 → sepuluh sampai dua puluh
    s = re(&RANGE, &format!(r"\b({NUM})\s?[-–]\s?({NUM})\b"))
        .replace_all(&s, |c: &Captures| format!("{} sampai {}", written_number(&c[1]), written_number(&c[2])))
        .into_owned();
    // 5 km, 2,5kg, 30°C, 3x
    s = re(&UNIT, &format!(r"\b({NUM})\s?(km/jam|km/h|kmh|km|kg|cm|mm|mg|ml|ltr|gr|°C|ºC|GB|MB|gb|mb|m|g|l|L|x)(?:\b|$)"))
        .replace_all(&s, |c: &Captures| match unit_word(&c[2]) {
            Some(unit) => format!("{} {unit}", written_number(&c[1])),
            None => c[0].to_owned(),
        })
        .into_owned();
    // every other number
    s = re(&PLAIN, &format!(r"\b({NUM})\b")).replace_all(&s, |c: &Captures| written_number(&c[1])).into_owned();
    // reduplication written with 2: "anak2" → "anak-anak"
    s = re(&REPEAT, r"\b([A-Za-z]{2,})2\b").replace_all(&s, "$1-$1").into_owned();
    // abbreviations, whole words, any case
    s = re(&WORD, r"(?i)\b(?:[a-z]\.[a-z]|[a-z]+)\b\.?")
        .replace_all(&s, |c: &Captures| {
            let raw = c.get(0).unwrap().as_str();
            let key = raw.trim_end_matches('.').to_lowercase();
            match ABBREVIATIONS.iter().find(|(a, _)| *a == key) {
                Some((_, spoken)) => {
                    // keep a sentence-ending dot that was not part of the abbreviation
                    spoken.to_string()
                }
                None => raw.to_owned(),
            }
        })
        .into_owned();
    s = s.replace('&', " dan ").replace(" @", " et ");
    // tidy spaces
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cardinals() {
        assert_eq!(number(0), "nol");
        assert_eq!(number(11), "sebelas");
        assert_eq!(number(12), "dua belas");
        assert_eq!(number(19), "sembilan belas");
        assert_eq!(number(20), "dua puluh");
        assert_eq!(number(45), "empat puluh lima");
        assert_eq!(number(100), "seratus");
        assert_eq!(number(111), "seratus sebelas");
        assert_eq!(number(250), "dua ratus lima puluh");
        assert_eq!(number(1000), "seribu");
        assert_eq!(number(1500), "seribu lima ratus");
        assert_eq!(number(2026), "dua ribu dua puluh enam");
        assert_eq!(number(15_000), "lima belas ribu");
        assert_eq!(number(100_000), "seratus ribu");
        assert_eq!(number(1_000_000), "satu juta");
        assert_eq!(number(2_500_000), "dua juta lima ratus ribu");
        assert_eq!(number(3_000_000_000), "tiga miliar");
        assert_eq!(number(1_001_001), "satu juta seribu satu");
    }

    #[test]
    fn written_numbers_with_dots_and_commas() {
        assert_eq!(written_number("1.500.000"), "satu juta lima ratus ribu");
        assert_eq!(written_number("2,5"), "dua koma lima");
        assert_eq!(written_number("3,14"), "tiga koma satu empat");
        assert_eq!(written_number("007"), "nol nol tujuh");
    }

    #[test]
    fn money() {
        assert_eq!(normalise("Harganya Rp 15.000 saja"), "Harganya lima belas ribu rupiah saja");
        assert_eq!(normalise("cuma Rp15rb"), "cuma lima belas ribu rupiah");
        assert_eq!(normalise("Rp 2,5 jt"), "dua koma lima juta rupiah");
        assert_eq!(normalise("IDR 50.000"), "lima puluh ribu rupiah");
        assert_eq!(normalise("ongkir 10rb"), "ongkir sepuluh ribu");
        assert_eq!(normalise("$5"), "lima dolar");
    }

    #[test]
    fn dates_and_times() {
        assert_eq!(normalise("28/11/2026"), "dua puluh delapan November dua ribu dua puluh enam");
        assert_eq!(normalise("tanggal 1-2-26"), "tanggal satu Februari dua ribu dua puluh enam");
        assert_eq!(normalise("jam 19.30 WIB"), "jam sembilan belas tiga puluh WIB");
        assert_eq!(normalise("pukul 07:00"), "pukul tujuh");
        assert_eq!(normalise("pukul 9.05"), "pukul sembilan lima");
        assert_eq!(normalise("HUT RI 17/8"), "HUT RI tujuh belas Agustus");
        assert_eq!(normalise("1/2 kg gula"), "setengah kg gula");
    }

    #[test]
    fn percent_ordinal_range_units() {
        assert_eq!(normalise("diskon 50%"), "diskon lima puluh persen");
        assert_eq!(normalise("naik 12,5 %"), "naik dua belas koma lima persen");
        assert_eq!(normalise("juara ke-3"), "juara ketiga");
        assert_eq!(normalise("yang ke-1"), "yang pertama");
        assert_eq!(normalise("umur 10-20 tahun"), "umur sepuluh sampai dua puluh tahun");
        assert_eq!(normalise("jaraknya 5 km"), "jaraknya lima kilometer");
        assert_eq!(normalise("berat 2,5kg"), "berat dua koma lima kilogram");
        assert_eq!(normalise("suhu 30°C"), "suhu tiga puluh derajat celsius");
        assert_eq!(normalise("ulangi 3x"), "ulangi tiga kali");
    }

    #[test]
    fn phone_numbers_digit_by_digit() {
        assert_eq!(normalise("hubungi 0812-3456-7890"), "hubungi nol delapan satu dua tiga empat lima enam tujuh delapan sembilan nol");
        assert_eq!(normalise("WA +6281234567"), "WA plus enam dua delapan satu dua tiga empat lima enam tujuh");
    }

    #[test]
    fn abbreviations_and_slang() {
        assert_eq!(normalise("yg penting dgn niat, dll"), "yang penting dengan niat, dan lain-lain");
        assert_eq!(normalise("Tdk bisa krn hujan"), "tidak bisa karena hujan");
        // slang stays slang
        assert_eq!(normalise("gak papa kalo gitu, keren bgt"), "gak papa kalo gitu, keren banget");
        assert_eq!(normalise("anak2 dan teman2"), "anak-anak dan teman-teman");
        assert_eq!(normalise("kopi & teh"), "kopi dan teh");
    }

    #[test]
    fn plain_text_is_untouched() {
        let t = "Selamat datang di channel kami, jangan lupa subscribe ya!";
        assert_eq!(normalise(t), t);
    }

    #[test]
    fn a_whole_sentence() {
        assert_eq!(
            normalise("Promo 12/12: beli 2 gratis 1, cuma Rp99rb s/d jam 23.59!"),
            "Promo dua belas Desember: beli dua gratis satu, cuma sembilan puluh sembilan ribu rupiah sampai dengan jam dua puluh tiga lima puluh sembilan!"
        );
    }
}
