// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Creative Apps contributors

//! English text written out for TTS: the basics (numbers, money,
//! percentages, ordinals, times, years, a few symbols). Supertonic and
//! Kokoro read plain English well; these are the cases they stumble on.

use std::sync::OnceLock;

use regex::{Captures, Regex};

const ONES: [&str; 20] = [
    "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen",
    "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
];
const TENS: [&str; 10] = ["", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"];

/// A whole number in words: 1234 → "one thousand two hundred thirty-four".
pub fn number(n: u64) -> String {
    fn below_thousand(n: u64) -> String {
        let mut out = Vec::new();
        if n >= 100 {
            out.push(format!("{} hundred", ONES[(n / 100) as usize]));
        }
        let r = n % 100;
        if r > 0 {
            out.push(if r < 20 {
                ONES[r as usize].to_owned()
            } else if r.is_multiple_of(10) {
                TENS[(r / 10) as usize].to_owned()
            } else {
                format!("{}-{}", TENS[(r / 10) as usize], ONES[(r % 10) as usize])
            });
        }
        out.join(" ")
    }
    if n == 0 {
        return "zero".to_owned();
    }
    let mut rest = n;
    let mut out = Vec::new();
    for (size, name) in [(1_000_000_000_000u64, "trillion"), (1_000_000_000, "billion"), (1_000_000, "million"), (1_000, "thousand")] {
        if rest >= size {
            out.push(format!("{} {name}", below_thousand(rest / size)));
            rest %= size;
        }
    }
    if rest > 0 {
        out.push(below_thousand(rest));
    }
    out.join(" ")
}

/// An ordinal: 1 → "first", 22 → "twenty-second".
pub fn ordinal(n: u64) -> String {
    let words = number(n);
    let (head, last) = match words.rfind([' ', '-']) {
        Some(i) => (&words[..=i], &words[i + 1..]),
        None => ("", words.as_str()),
    };
    let last = match last {
        "one" => "first".to_owned(),
        "two" => "second".to_owned(),
        "three" => "third".to_owned(),
        "five" => "fifth".to_owned(),
        "eight" => "eighth".to_owned(),
        "nine" => "ninth".to_owned(),
        "twelve" => "twelfth".to_owned(),
        w if w.ends_with('y') => format!("{}ieth", &w[..w.len() - 1]),
        w => format!("{w}th"),
    };
    format!("{head}{last}")
}

/// A year: 1998 → "nineteen ninety-eight", 2005 → "two thousand five",
/// 2026 → "twenty twenty-six".
pub fn year(y: u64) -> String {
    if (2000..2010).contains(&y) || y.is_multiple_of(1000) {
        return number(y);
    }
    let (hi, lo) = (y / 100, y % 100);
    if lo == 0 {
        return format!("{} hundred", number(hi));
    }
    if lo < 10 {
        return format!("{} oh {}", number(hi), number(lo));
    }
    format!("{} {}", number(hi), number(lo))
}

fn re(cell: &'static OnceLock<Regex>, pattern: &str) -> &'static Regex {
    cell.get_or_init(|| Regex::new(pattern).expect("pattern"))
}

const NUM: &str = r"\d{1,3}(?:,\d{3})+(?:\.\d+)?|\d+(?:\.\d+)?";

/// A number as written in English ("1,500", "2.5") in words.
pub fn written_number(s: &str) -> String {
    let (whole, frac) = match s.split_once('.') {
        Some((w, f)) => (w, Some(f)),
        None => (s, None),
    };
    let w: String = whole.chars().filter(|c| c.is_ascii_digit()).collect();
    let mut out = w.parse::<u64>().map(number).unwrap_or_default();
    if let Some(f) = frac.filter(|f| !f.is_empty()) {
        out.push_str(" point");
        for d in f.chars().filter_map(|c| c.to_digit(10)) {
            out.push(' ');
            out.push_str(ONES[d as usize]);
        }
    }
    out
}

/// `text` written out for an English TTS voice.
pub fn normalise(text: &str) -> String {
    static MONEY: OnceLock<Regex> = OnceLock::new();
    static PERCENT: OnceLock<Regex> = OnceLock::new();
    static ORD: OnceLock<Regex> = OnceLock::new();
    static TIME: OnceLock<Regex> = OnceLock::new();
    static YEAR: OnceLock<Regex> = OnceLock::new();
    static PLAIN: OnceLock<Regex> = OnceLock::new();
    let mut s = text.to_owned();
    s = re(&MONEY, r"\$(\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{2}))?")
        .replace_all(&s, |c: &Captures| {
            let dollars: u64 = c[1].replace(',', "").parse().unwrap_or(0);
            let cents: u64 = c.get(2).and_then(|m| m.as_str().parse().ok()).unwrap_or(0);
            let d = format!("{} dollar{}", number(dollars), if dollars == 1 { "" } else { "s" });
            if cents > 0 { format!("{d} and {} cent{}", number(cents), if cents == 1 { "" } else { "s" }) } else { d }
        })
        .into_owned();
    s = re(&PERCENT, &format!(r"({NUM})\s?%")).replace_all(&s, |c: &Captures| format!("{} percent", written_number(&c[1]))).into_owned();
    s = re(&ORD, r"\b(\d+)(st|nd|rd|th)\b")
        .replace_all(&s, |c: &Captures| ordinal(c[1].parse().unwrap_or(0)))
        .into_owned();
    s = re(&TIME, r"\b([01]?\d|2[0-3]):([0-5]\d)\s?(am|pm|AM|PM)?\b")
        .replace_all(&s, |c: &Captures| {
            let h: u64 = c[1].parse().unwrap_or(0);
            let m: u64 = c[2].parse().unwrap_or(0);
            let mut out = number(h);
            match m {
                0 if c.get(3).is_none() => out.push_str(" o'clock"),
                0 => {}
                1..=9 => out.push_str(&format!(" oh {}", number(m))),
                _ => out.push_str(&format!(" {}", number(m))),
            }
            if let Some(ap) = c.get(3) {
                out.push_str(if ap.as_str().eq_ignore_ascii_case("am") { " a m" } else { " p m" });
            }
            out
        })
        .into_owned();
    // a bare four-digit 1100–2099 reads as a year
    s = re(&YEAR, r"\b(1[1-9]\d\d|20\d\d)\b(?:[^,.\d]|$)")
        .replace_all(&s, |c: &Captures| {
            let whole = &c[0];
            let y: u64 = c[1].parse().unwrap_or(0);
            format!("{}{}", year(y), &whole[c[1].len()..])
        })
        .into_owned();
    s = re(&PLAIN, &format!(r"\b({NUM})\b")).replace_all(&s, |c: &Captures| written_number(&c[1])).into_owned();
    s = s.replace('&', " and ");
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn numbers_and_ordinals() {
        assert_eq!(number(0), "zero");
        assert_eq!(number(42), "forty-two");
        assert_eq!(number(1234), "one thousand two hundred thirty-four");
        assert_eq!(number(1_000_000), "one million");
        assert_eq!(ordinal(1), "first");
        assert_eq!(ordinal(22), "twenty-second");
        assert_eq!(ordinal(40), "fortieth");
        assert_eq!(ordinal(112), "one hundred twelfth");
    }

    #[test]
    fn years() {
        assert_eq!(year(1998), "nineteen ninety-eight");
        assert_eq!(year(2005), "two thousand five");
        assert_eq!(year(2026), "twenty twenty-six");
        assert_eq!(year(1905), "nineteen oh five");
    }

    #[test]
    fn sentences() {
        assert_eq!(normalise("It costs $5.50 & ships in 2 days"), "It costs five dollars and fifty cents and ships in two days");
        assert_eq!(normalise("50% off on the 3rd"), "fifty percent off on the third");
        assert_eq!(normalise("Meet at 7:05 pm"), "Meet at seven oh five p m");
        assert_eq!(normalise("Open at 9:00"), "Open at nine o'clock");
        assert_eq!(normalise("Back in 1998 we had 1,500 users"), "Back in nineteen ninety-eight we had one thousand five hundred users");
        assert_eq!(normalise("pi is 3.14"), "pi is three point one four");
    }
}
