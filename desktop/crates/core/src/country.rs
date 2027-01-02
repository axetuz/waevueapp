//! Country codes, their flags and names (CLDR).

const TABLE: &str = include_str!("countries.tsv");

fn rows() -> impl Iterator<Item = (&'static str, &'static str, &'static str)> {
    TABLE.lines().filter_map(|line| {
        let mut parts = line.split('\t');
        Some((parts.next()?, parts.next()?, parts.next()?))
    })
}

/// The Russian and the English name.
pub fn names(code: &str) -> Option<(&'static str, &'static str)> {
    rows().find(|row| row.0 == code).map(|row| (row.1, row.2))
}

const FIRST: u32 = 0x1F1E6;

/// The code of the flag that a text begins with, after spaces and invisible characters.
pub fn leading_flag(text: &str) -> Option<String> {
    let mut letters = text
        .chars()
        .skip_while(|c| {
            c.is_whitespace()
                || matches!(
                    c,
                    '\u{ad}' | '\u{200b}'..='\u{200f}' | '\u{2060}' | '\u{feff}'
                )
        })
        .map(|c| {
            (c as u32)
                .checked_sub(FIRST)
                .filter(|&i| i < 26)
                .map(|i| (b'A' + i as u8) as char)
        });
    Some([letters.next()??, letters.next()??].iter().collect())
}

pub fn is_flag_part(c: char) -> bool {
    (FIRST..FIRST + 26).contains(&(c as u32))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn flags() {
        assert_eq!(leading_flag("\u{200b} 🇩🇪 Berlin").as_deref(), Some("DE"));
        assert_eq!(leading_flag("Berlin 🇩🇪"), None);
        assert_eq!(leading_flag("🇩"), None);
        assert_eq!(leading_flag(""), None);
    }

    #[test]
    fn country_names() {
        assert_eq!(names("DE"), Some(("Германия", "Germany")));
        assert_eq!(names("QQ"), None);
    }
}
