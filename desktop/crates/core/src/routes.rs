//! The rules of the user and the routing document for the core, see android/backend/routes.go.

use crate::{
    server::ascii_host,
    settings::{Group, Ipv6, Rules, Settings},
};
use serde_json::{Value, json};

const LIMIT: usize = 512;

/// The rules on the lines of a field. A line may hold several, except for a regular expression.
fn split(text: &str) -> impl Iterator<Item = &str> {
    text.lines().map(str::trim).flat_map(|line| {
        let whole = line
            .get(..7)
            .is_some_and(|start| start.eq_ignore_ascii_case("regexp:"));
        let parts: Vec<&str> = if whole {
            vec![line]
        } else {
            line.split(|c: char| c.is_whitespace() || c == ',')
                .collect()
        };
        parts.into_iter().filter(|rule| !rule.is_empty())
    })
}

/// A rule as the core reads it: a link becomes its site, a name in another alphabet is encoded.
fn clean(rule: &str) -> Option<String> {
    if let Some((kind, pattern)) = rule.split_once(':')
        && kind.eq_ignore_ascii_case("regexp")
    {
        return Some(format!("regexp:{}", pattern.trim()));
    }
    let lower = rule.to_lowercase();
    if lower.starts_with("https://") || lower.starts_with("http://") {
        let link = url::Url::parse(&lower)
            .ok()
            .filter(|link| link.username().is_empty())?;
        return Some(link.host_str()?.trim_matches(['[', ']']).to_owned());
    }
    let (kind, name) = match lower.split_once(':') {
        Some((kind @ ("domain" | "full"), name)) => (format!("{kind}:"), name),
        _ => (String::new(), lower.as_str()),
    };
    let name = name.strip_prefix("*.").unwrap_or(name);
    if name.is_ascii() {
        Some(format!("{kind}{name}"))
    } else {
        Some(format!("{kind}{}", ascii_host(name)?))
    }
}

/// The rules of the groups, in the order block, vpn, direct.
pub struct Draft([Vec<String>; 3]);

impl Draft {
    pub fn new(settings: &Settings) -> Result<Self, String> {
        let rules = &settings.rules;
        let mut groups = [Vec::new(), Vec::new(), Vec::new()];
        for (group, text) in groups
            .iter_mut()
            .zip([&rules.block, &rules.vpn, &rules.direct])
        {
            for rule in split(text) {
                group.push(clean(rule).ok_or_else(|| wrong(rule))?);
            }
            if group.len() > LIMIT {
                return Err(format!("Максимум {LIMIT} правил в одном списке"));
            }
        }
        Ok(Self(groups))
    }

    /// All rules in one list, for the core to say what each one is.
    pub fn all(&self) -> Vec<String> {
        self.0.concat()
    }

    /// The document. `kinds` is the answer of the core for `all`.
    pub fn finish(self, settings: &Settings, kinds: &[i64]) -> Result<Value, String> {
        let mut document = json!({ "mask": settings.mask });
        if settings.ipv6 == Ipv6::Off {
            // The tunnel takes IPv6 all the same, or it would go around the VPN; the core closes it.
            document["ipv6"] = json!(false);
        }
        let mut kinds = kinds.iter();
        for (name, group) in ["block", "vpn", "direct"].into_iter().zip(self.0) {
            let (mut domains, mut ips) = (Vec::new(), Vec::new());
            for rule in group {
                let kind = kinds.next().copied().unwrap_or_default();
                verdict(&rule, kind)?;
                if kind == 1 {
                    domains.push(rule);
                } else {
                    ips.push(rule);
                }
            }
            document[name] = json!({ "domains": domains, "ips": ips });
        }
        Ok(document)
    }
}

/// The rules in a text that was typed or pasted, as they are kept: each once and written like the core reads
/// it, but with names in the alphabet of the user.
pub fn typed(text: &str) -> Result<Vec<Typed>, String> {
    let mut rules: Vec<Typed> = Vec::new();
    for rule in split(text) {
        let ready = clean(rule).ok_or_else(|| wrong(rule))?;
        let shown = if is_encoded(&ready) {
            let lower = rule.to_lowercase();
            let name = lower.trim_start_matches("*.");
            // A link is shown as its site, in whichever alphabet it is.
            if lower.contains("://") {
                ready.clone()
            } else {
                name.to_owned()
            }
        } else {
            ready.clone()
        };
        if !rules.iter().any(|other| other.ready == ready) {
            rules.push(Typed { shown, ready });
        }
    }
    if rules.is_empty() {
        return Err("Укажите сайт, адрес или категорию".into());
    }
    if rules.len() > LIMIT {
        return Err(format!("Максимум {LIMIT} правил в одном списке"));
    }
    Ok(rules)
}

#[derive(Debug)]
pub struct Typed {
    pub shown: String,
    pub ready: String,
}

impl Rules {
    /// Writes each rule on a line of its own. A list with a mistake stays as it is.
    pub(crate) fn tidy(&mut self) {
        for text in [&mut self.block, &mut self.vpn, &mut self.direct] {
            if let Ok(rules) = typed(text) {
                *text = join(rules.into_iter().map(|rule| rule.shown));
            }
        }
    }

    /// Puts rules into a group. A rule is in one group only: it leaves the others. `instead` is the rule that
    /// they take the place of.
    pub fn place(
        &mut self,
        group: Group,
        new: Vec<Typed>,
        instead: Option<&str>,
    ) -> Result<(), String> {
        let mut lists = [&self.block, &self.vpn, &self.direct]
            .map(|text| text.lines().map(str::to_owned).collect::<Vec<_>>());
        let place = lists[group as usize]
            .iter()
            .position(|rule| Some(rule.as_str()) == instead);
        let is_old = |rule: &str| {
            Some(rule) == instead
                || clean(rule).is_some_and(|ready| new.iter().any(|rule| rule.ready == ready))
        };
        let before = lists[group as usize][..place.unwrap_or_default()]
            .iter()
            .filter(|rule| !is_old(rule))
            .count();
        for list in &mut lists {
            list.retain(|rule| !is_old(rule));
        }
        let list = &mut lists[group as usize];
        let place = place.map_or(list.len(), |_| before);
        list.splice(place..place, new.into_iter().map(|rule| rule.shown));
        if list.len() > LIMIT {
            return Err(format!("Максимум {LIMIT} правил в одном списке"));
        }
        [self.block, self.vpn, self.direct] = lists.map(|list| join(list.into_iter()));
        Ok(())
    }

    pub fn remove(&mut self, group: Group, rule: &str) {
        let text = match group {
            Group::Block => &mut self.block,
            Group::Vpn => &mut self.vpn,
            Group::Direct => &mut self.direct,
        };
        *text = join(text.lines().filter(|line| *line != rule).map(str::to_owned));
    }
}

fn join(rules: impl Iterator<Item = String>) -> String {
    rules.collect::<Vec<_>>().join("\n")
}

fn is_encoded(rule: &str) -> bool {
    !rule.starts_with("regexp:") && rule.split(['.', ':']).any(|part| part.starts_with("xn--"))
}

/// Says what is wrong with a rule, by the answer of the core about it.
pub fn verdict(rule: &str, kind: i64) -> Result<(), String> {
    match kind {
        1 | 2 => Ok(()),
        -1 => Err(format!("Списка «{rule}» нет в геобазах")),
        _ => Err(wrong(rule)),
    }
}

fn wrong(rule: &str) -> String {
    format!(
        "Проверьте правило «{}»",
        rule.chars().take(40).collect::<String>()
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settings::Rules;

    fn settings(direct: &str) -> Settings {
        Settings {
            rules: Rules {
                direct: direct.into(),
                ..Rules::default()
            },
            ..Settings::default()
        }
    }

    #[test]
    fn rules_are_written_as_the_core_reads_them() {
        let text = "Example.org, *.test.org\nhttps://Site.org:8443/a?b#c\nregexp:^a, b$\nfull:пример.рф\nhttp://[2001:db8::1]/ 10.0.0.0/8";
        let draft = Draft::new(&settings(text)).unwrap();
        let expected = [
            "example.org",
            "test.org",
            "site.org",
            "regexp:^a, b$",
            "full:xn--e1afmkfd.xn--p1ai",
            "2001:db8::1",
            "10.0.0.0/8",
        ];
        assert_eq!(draft.all(), expected);
        assert!(Draft::new(&settings("https://user@site.org")).is_err());
        assert!(Draft::new(&settings(&"a.org ".repeat(513))).is_err());
    }

    #[test]
    fn typed_rules() {
        let rules =
            typed("Пример.рф, https://site.org/a full:тест.рф site.org\nregexp:a b").unwrap();
        let shown: Vec<_> = rules.iter().map(|rule| rule.shown.as_str()).collect();
        assert_eq!(
            shown,
            ["пример.рф", "site.org", "full:тест.рф", "regexp:a b"]
        );
        assert_eq!(rules[0].ready, "xn--e1afmkfd.xn--p1ai");
        assert!(typed(" , ").is_err() && typed("https://user@site.org").is_err());
    }

    #[test]
    fn groups() {
        let mut rules = Rules {
            block: "A.org b.org, c.org".into(),
            vpn: "geoip:de".into(),
            direct: "a.org https://user@site.org".into(),
        };
        rules.tidy();
        assert_eq!(rules.block, "a.org\nb.org\nc.org");
        // What cannot be read is left for the user to put right.
        assert_eq!(rules.direct, "a.org https://user@site.org");
        rules.direct.clear();
        let mut put = |group, text: &str, instead| {
            rules.place(group, typed(text).unwrap(), instead).unwrap();
            [&rules.block, &rules.vpn, &rules.direct].map(|text| text.replace('\n', " "))
        };
        // Another place, a mistake put right, a rule that is there already, a new one.
        assert_eq!(
            put(Group::Vpn, "B.org", None),
            ["a.org c.org", "geoip:de b.org", ""]
        );
        assert_eq!(
            put(Group::Vpn, "geoip:fr d.org", Some("geoip:de")),
            ["a.org c.org", "geoip:fr d.org b.org", ""]
        );
        assert_eq!(
            put(Group::Vpn, "d.org", Some("b.org")),
            ["a.org c.org", "geoip:fr d.org", ""]
        );
        assert_eq!(
            put(Group::Direct, "e.org", Some("a.org")),
            ["c.org", "geoip:fr d.org", "e.org"]
        );
        rules.remove(Group::Vpn, "geoip:fr");
        assert_eq!(rules.vpn, "d.org");
        let many: String = (0..LIMIT).map(|i| format!("{i}.org ")).collect();
        assert!(
            rules
                .place(Group::Direct, typed(&many).unwrap(), None)
                .is_err()
        );
    }

    #[test]
    fn document() {
        let settings = settings("a.org 192.0.2.1");
        let draft = || Draft::new(&settings).unwrap();
        let document = draft().finish(&settings, &[1, 2]).unwrap();
        assert_eq!(
            (&document["mask"], &document["ipv6"]),
            (&json!(1), &Value::Null)
        );
        let off = Settings {
            ipv6: Ipv6::Off,
            ..settings.clone()
        };
        let closed = draft().finish(&off, &[1, 2]).unwrap();
        assert_eq!(closed["ipv6"], json!(false));
        assert_eq!(
            document["direct"],
            json!({ "domains": ["a.org"], "ips": ["192.0.2.1"] })
        );
        assert_eq!(document["block"], json!({ "domains": [], "ips": [] }));
        for kinds in [&[1][..], &[1, 0], &[-1, 2]] {
            assert!(draft().finish(&settings, kinds).is_err(), "{kinds:?}");
        }
    }
}
