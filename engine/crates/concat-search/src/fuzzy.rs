//! Typos: each word asked, corrected to the nearest word the catalogue knows.

/// `query` (normalised) with each word that the catalogue doesn't know
/// replaced by its nearest known word: one edit for words up to five
/// letters, two for longer ones (Damerau: a swap of two letters is one
/// edit). Words already known, and words with no near neighbour, stay.
pub fn correct(query: &str, vocabulary: &[String]) -> String {
    query
        .split(' ')
        .map(|word| {
            if word.chars().count() < 3 || vocabulary.binary_search_by(|v| v.as_str().cmp(word)).is_ok() {
                return word.to_owned();
            }
            let allowed = if word.chars().count() <= 5 { 1 } else { 2 };
            let mut best: Option<(usize, &String)> = None;
            for candidate in vocabulary {
                let diff = candidate.chars().count().abs_diff(word.chars().count());
                if diff > allowed {
                    continue;
                }
                if let Some(d) = distance(word, candidate, allowed) {
                    if best.is_none_or(|(b, c)| d < b || (d == b && candidate.len() < c.len())) {
                        best = Some((d, candidate));
                    }
                }
            }
            best.map(|(_, c)| c.clone()).unwrap_or_else(|| word.to_owned())
        })
        .collect::<Vec<_>>()
        .join(" ")
}

/// Damerau-Levenshtein (optimal string alignment) distance between `a` and
/// `b`, or `None` when it is more than `max`.
pub fn distance(a: &str, b: &str, max: usize) -> Option<usize> {
    let a: Vec<char> = a.chars().collect();
    let b: Vec<char> = b.chars().collect();
    let (n, m) = (a.len(), b.len());
    if n.abs_diff(m) > max {
        return None;
    }
    let mut d = vec![vec![0usize; m + 1]; n + 1];
    for (i, row) in d.iter_mut().enumerate() {
        row[0] = i;
    }
    for j in 0..=m {
        d[0][j] = j;
    }
    for i in 1..=n {
        let mut row_min = usize::MAX;
        for j in 1..=m {
            let cost = usize::from(a[i - 1] != b[j - 1]);
            let mut v = (d[i - 1][j] + 1).min(d[i][j - 1] + 1).min(d[i - 1][j - 1] + cost);
            if i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1] {
                v = v.min(d[i - 2][j - 2] + 1);
            }
            d[i][j] = v;
            row_min = row_min.min(v);
        }
        if row_min > max {
            return None;
        }
    }
    (d[n][m] <= max).then_some(d[n][m])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn edits() {
        assert_eq!(distance("ledakn", "ledakan", 2), Some(1));
        assert_eq!(distance("teh", "the", 1), Some(1));
        assert_eq!(distance("speed", "sound", 2), None);
    }

    #[test]
    fn correcting() {
        let mut v: Vec<String> = ["ledakan", "latar", "hapus", "speed"].iter().map(|s| s.to_string()).collect();
        v.sort();
        assert_eq!(correct("hapus lattar", &v), "hapus latar");
        assert_eq!(correct("ledakn", &v), "ledakan");
        assert_eq!(correct("zzzzz", &v), "zzzzz");
    }
}
