//! Reads a subscription: Xray profiles in JSON, or VLESS and Trojan links. Of a profile the main exit is
//! kept and those that its balancer shares the work with. Routing, DNS and all other exits belong to the
//! app, not to whoever serves the subscription.

use crate::{country, first, server, text};
use base64::{
    Engine, alphabet,
    engine::{DecodePaddingMode, GeneralPurpose, GeneralPurposeConfig},
};
use percent_encoding::percent_decode_str;
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};
use std::{collections::HashSet, sync::LazyLock};
use url::Url;

const LIMIT: usize = 128;
/// Of the servers of one location.
const NODES: usize = 16;

/// A location of the account.
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Row {
    /// "Германия, Берлин": also what the choice of the user is remembered by.
    pub name: String,
    pub code: String,
    /// {"outbounds": [exit]}. The address of the server and its keys: never shown.
    pub profile: Value,
    /// The same of the other servers that the location has behind a balancer.
    #[serde(default)]
    pub others: Vec<Value>,
}

impl Row {
    /// The profiles of all its servers, the main one first.
    pub fn profiles(&self) -> impl Iterator<Item = &Value> {
        std::iter::once(&self.profile).chain(&self.others)
    }
}

#[derive(Debug, PartialEq)]
pub enum Problem {
    Placeholder,
    NoProfiles,
    NoMatch,
}

/// The servers of the allowed countries, in the order of the API.
pub fn rows(input: &str, countries: &[String]) -> Result<Vec<Row>, Problem> {
    let parsed = parse(input);
    if !parsed.is_empty() && parsed.iter().all(|(_, config)| is_placeholder(config)) {
        return Err(Problem::Placeholder);
    }
    if parsed.is_empty() {
        return Err(Problem::NoProfiles);
    }
    let mut rows: Vec<Row> = Vec::new();
    let (mut seen, mut names) = (HashSet::new(), HashSet::new());
    for code in countries.iter().map(|code| code.to_uppercase()) {
        if !seen.insert(code.clone()) {
            continue;
        }
        for (label, config) in &parsed {
            if country::leading_flag(&text(config, "remarks")).as_deref() != Some(&code) {
                continue;
            }
            let mut profiles = exits(config).into_iter();
            let Some(profile) = profiles.next() else {
                continue;
            };
            let base = name(label, &code);
            let mut name = base.clone();
            let mut number = 2;
            while !names.insert(name.clone()) {
                name = format!("{base} · {number}");
                number += 1;
            }
            rows.push(Row {
                name,
                code: code.clone(),
                profile,
                others: profiles.collect(),
            });
        }
    }
    if rows.is_empty() {
        Err(Problem::NoMatch)
    } else {
        Ok(rows)
    }
}

/// Labels with their profiles.
fn parse(input: &str) -> Vec<(String, Value)> {
    let input = input.trim_start_matches('\u{feff}').trim();
    let decoded;
    let text = if input.starts_with(['{', '[']) || input.contains("://") {
        input
    } else {
        decoded = decode_base64(input).unwrap_or_default();
        decoded.trim()
    };
    let mut result = Vec::new();
    if text.starts_with(['{', '[']) {
        if let Ok(value) = serde_json::from_str(text) {
            unpack(value, &mut result, 0);
        }
    } else {
        for line in text.lines().take(4 * LIMIT) {
            add_link(line, &json!({}), &mut result);
        }
    }
    result.truncate(LIMIT);
    result
}

fn decode_base64(text: &str) -> Option<String> {
    let config = GeneralPurposeConfig::new()
        .with_decode_padding_mode(DecodePaddingMode::Indifferent)
        .with_decode_allow_trailing_bits(true);
    let clean: String = text
        .chars()
        .filter(|c| !c.is_whitespace())
        .map(|c| match c {
            '-' => '+',
            '_' => '/',
            c => c,
        })
        .collect();
    String::from_utf8(
        GeneralPurpose::new(&alphabet::STANDARD, config)
            .decode(clean)
            .ok()?,
    )
    .ok()
}

fn unpack(value: Value, result: &mut Vec<(String, Value)>, depth: usize) {
    if depth > 4 || result.len() >= LIMIT {
        return;
    }
    match value {
        Value::Array(list) => list
            .into_iter()
            .for_each(|item| unpack(item, result, depth + 1)),
        Value::String(text) if text.trim_start().starts_with(['{', '[']) => {
            if let Ok(value) = serde_json::from_str(&text) {
                unpack(value, result, depth + 1);
            }
        }
        Value::String(text) => add_link(&text, &json!({}), result),
        Value::Object(mut item) => {
            if !item.contains_key("outbounds") && !item.contains_key("config") {
                for key in [
                    "servers",
                    "data",
                    "response",
                    "profiles",
                    "configs",
                    "subscription",
                ] {
                    if let Some(inner) = item.remove(key) {
                        return unpack(inner, result, depth + 1);
                    }
                }
            }
            add_item(Value::Object(item), result);
        }
        _ => {}
    }
}

fn add_item(item: Value, result: &mut Vec<(String, Value)>) {
    let inner = ["config", "xray", "link"]
        .iter()
        .map(|key| &item[*key])
        .find(|value| !value.is_null());
    let config = match inner {
        Some(Value::String(text))
            if text.contains("://") && !text.trim_start().starts_with('{') =>
        {
            return add_link(text, &item, result);
        }
        Some(Value::String(text)) => serde_json::from_str(text).unwrap_or_default(),
        Some(Value::Object(config)) => Value::Object(config.clone()),
        _ => item.clone(),
    };
    if config["outbounds"].is_array() {
        result.push((label(&item, &config), config));
    }
}

fn add_link(line: &str, item: &Value, result: &mut Vec<(String, Value)>) {
    if let Some(config) = from_link(line.trim()) {
        result.push((label(item, &config), config));
    }
}

fn label(item: &Value, config: &Value) -> String {
    let own = first(item, &["city", "name", "remarks", "title"]);
    if own.is_empty() {
        text(config, "remarks")
    } else {
        own
    }
}

/// A subscription without access has servers that lead nowhere, with a message in the names.
fn is_placeholder(config: &Value) -> bool {
    let exit = &config["outbounds"][0];
    let peer = &exit["settings"]["vnext"][0];
    let Some(address) = peer["address"].as_str() else {
        return false;
    };
    let security = exit["streamSettings"]["security"].as_str().unwrap_or("");
    matches!(security, "none" | "")
        && (address.starts_with("127.")
            || matches!(address, "0.0.0.0" | "::1")
            || peer["port"].as_u64().unwrap_or(0) == 0)
}

/// The main exit, which is the first that leads to a server, and the ones that a balancer puts next to it.
fn exits(config: &Value) -> Vec<Value> {
    let all = config["outbounds"].as_array().into_iter().flatten();
    let servers: Vec<&Value> = all.filter(|exit| is_server(exit)).collect();
    let Some((main, profile)) = servers.first().and_then(|main| Some((*main, exit(main)?))) else {
        return Vec::new();
    };
    let balancers: Vec<Vec<&str>> = config["routing"]["balancers"]
        .as_array()
        .into_iter()
        .flatten()
        .map(|balancer| {
            let selector = balancer["selector"].as_array().into_iter().flatten();
            selector.filter_map(Value::as_str).collect()
        })
        .collect();
    // As in Xray, a selector is how the tags begin.
    let picks = |balancer: &Vec<&str>, exit: &Value| {
        let tag = exit["tag"].as_str().unwrap_or("");
        balancer.iter().any(|start| tag.starts_with(start))
    };
    // Another balancer may be there for something else, say for the sites of one country.
    let own = balancers.iter().any(|balancer| picks(balancer, main));
    let mut known = HashSet::from([server::id(&profile)]);
    let mut list = vec![profile];
    for other in &servers[1..] {
        let chosen = balancers
            .iter()
            .any(|balancer| picks(balancer, other) && (!own || picks(balancer, main)));
        if !chosen || list.len() >= NODES {
            continue;
        }
        if let Some(profile) = exit(other)
            && known.insert(server::id(&profile))
        {
            list.push(profile);
        }
    }
    list
}

/// Whether an exit leads to a server and not to the internet, to nowhere or to the core itself.
fn is_server(exit: &Value) -> bool {
    let protocol = exit["protocol"].as_str().unwrap_or("");
    !matches!(protocol, "" | "freedom" | "blackhole" | "dns" | "loopback")
}

/// An exit without what the core does not take and does not need.
fn exit(exit: &Value) -> Option<Value> {
    let mut exit = exit.as_object()?.clone();
    if exit.get("mux").is_some_and(|mux| mux["enabled"] == false) {
        exit.remove("mux");
    }
    let hysteria = exit
        .get("protocol")
        .is_some_and(|protocol| protocol == "hysteria");
    if let Some(stream) = exit
        .get_mut("streamSettings")
        .and_then(Value::as_object_mut)
    {
        let only = |value: &Value, key: &str| {
            value
                .as_object()
                .is_some_and(|m| m.len() == 1 && m.contains_key(key))
        };
        if hysteria
            && stream
                .get("finalmask")
                .is_some_and(|mask| only(mask, "quicParams"))
        {
            stream.remove("finalmask");
        }
        if stream.get("tcpSettings").is_some_and(|tcp| {
            tcp.as_object().is_some_and(Map::is_empty)
                || only(tcp, "header") && tcp["header"]["type"] == "none"
        }) {
            stream.remove("tcpSettings");
        }
        if let Some(reality) = stream
            .get_mut("realitySettings")
            .and_then(Value::as_object_mut)
        {
            reality.remove("show");
        }
    }
    Some(json!({ "outbounds": [exit] }))
}

/// "Германия, Берлин" of a label like "🇩🇪 Germany Berlin | VLESS".
fn name(label: &str, code: &str) -> String {
    let (russian, english) = country::names(code).unwrap_or((code, code));
    let clean: String = label
        .chars()
        .filter(|c| !country::is_flag_part(*c) && !c.is_control())
        .collect();
    let city = city(clean.trim(), [russian, english, code, alias(code)]);
    let name = if city.is_empty() {
        russian.to_owned()
    } else {
        format!("{russian}, {city}")
    };
    name.chars().take(80).collect()
}

/// How providers call some countries besides the code and the name.
fn alias(code: &str) -> &str {
    match code {
        "US" => "USA",
        "GB" => "UK",
        "AE" => "UAE",
        code => code,
    }
}

/// Only the city: without the country, its code and technical details.
fn city(label: &str, countries: [&str; 4]) -> String {
    static TECH: LazyLock<Regex> = LazyLock::new(|| {
        let words = "vless|vmess|trojan|reality|xhttp|grpc|ws|tcp|udp|tls|hysteria2?|hy2|xtls|vision|cdn|premium|free|test|gbps|mbps|ipv[46]";
        Regex::new(&format!(r"(?i)\b({words})\b|\d")).expect("a constant pattern")
    });
    static PARTS: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"[|·•,/()\[\]]|\s[-–—]\s").expect("a constant pattern"));
    static NAME: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^[\p{L} .'’-]{2,40}$").expect("a constant pattern"));
    let mut text = label.to_owned();
    for country in countries {
        let edge = r"[\s,|·•\-–—/()\[\]]";
        if let Ok(pattern) = Regex::new(&format!(
            r"(?i)(^|{edge}){}($|{edge})",
            regex::escape(country)
        )) {
            text = pattern.replace_all(&text, "$1$2").into_owned();
        }
    }
    PARTS
        .split(&text)
        .map(|part| part.trim_matches(|c: char| c.is_whitespace() || "-–—:".contains(c)))
        .map(|part| part.split_whitespace().collect::<Vec<_>>().join(" "))
        .find(|part| NAME.is_match(part) && !TECH.is_match(part))
        .unwrap_or_default()
}

fn from_link(link: &str) -> Option<Value> {
    let url = Url::parse(link).ok()?;
    let vless = match url.scheme() {
        "vless" => true,
        "trojan" => false,
        _ => return None,
    };
    let decode = |text: &str| {
        percent_decode_str(text)
            .decode_utf8()
            .ok()
            .map(|text| text.into_owned())
    };
    let query: Vec<(String, String)> = url
        .query()
        .unwrap_or("")
        .split('&')
        .filter_map(|pair| pair.split_once('='))
        .filter_map(|(key, value)| Some((decode(key)?, decode(value)?)))
        .collect();
    let given = |key: &str| {
        query
            .iter()
            .find(|pair| pair.0 == key)
            .map(|pair| pair.1.as_str())
    };
    let param = |key: &str, otherwise: &str| {
        given(key)
            .filter(|v| !v.is_empty())
            .unwrap_or(otherwise)
            .to_owned()
    };
    // A link that turns the check of the certificate off is not taken.
    if param("allowInsecure", "0") != "0" || param("insecure", "0") != "0" {
        return None;
    }
    let user = decode(url.username()).filter(|user| !user.is_empty())?;
    let host = decode(url.host_str()?)?.trim_matches(['[', ']']).to_owned();
    let network = param("type", "tcp");
    let security = param("security", if vless { "" } else { "tls" });

    let mut tls = json!({ "serverName": param("sni", &host) });
    let mut copy = |target: &str, key: &str| {
        if let Some(value) = given(key) {
            tls[target] = json!(value);
        }
    };
    copy("fingerprint", "fp");
    match security.as_str() {
        "reality" => {
            copy("publicKey", "pbk");
            copy("spiderX", "spx");
            tls["shortId"] = json!(param("sid", ""));
        }
        "tls" => {
            if let Some(alpn) = given("alpn") {
                tls["alpn"] = json!(alpn.split(',').collect::<Vec<_>>());
            }
        }
        _ => return None,
    }
    let mut stream = json!({ "network": network, "security": security });
    stream[format!("{security}Settings")] = tls;
    match network.as_str() {
        "ws" => {
            stream["wsSettings"] = json!({ "path": param("path", "/"), "host": param("host", "") })
        }
        "grpc" => {
            stream["grpcSettings"] = json!({ "serviceName": param("serviceName", ""), "authority": param("authority", "") });
        }
        "xhttp" => {
            stream["xhttpSettings"] = json!({ "path": param("path", "/"), "host": param("host", ""), "mode": param("mode", "auto") });
        }
        _ => {}
    }
    let mut peer = json!({ "address": host, "port": url.port()? });
    let list = if vless {
        let mut account = json!({ "id": user, "encryption": param("encryption", "none") });
        if let Some(flow) = given("flow").filter(|flow| !flow.is_empty()) {
            account["flow"] = json!(flow);
        }
        peer["users"] = json!([account]);
        "vnext"
    } else {
        peer["password"] = json!(user);
        "servers"
    };
    Some(json!({
        "remarks": decode(url.fragment().unwrap_or(""))?,
        "outbounds": [{ "protocol": url.scheme(), "settings": { list: [peer] }, "streamSettings": stream }],
    }))
}

#[cfg(test)]
mod tests {
    use super::*;

    const ID: &str = "11111111-2222-4333-8444-555555555555";

    fn codes(list: &[&str]) -> Vec<String> {
        list.iter().map(|code| code.to_string()).collect()
    }

    fn profile(remarks: &str) -> Value {
        json!({
            "remarks": remarks,
            "dns": { "servers": ["6.6.6.6"] },
            "routing": { "rules": [] },
            "outbounds": [
                { "tag": "proxy", "protocol": "vless", "mux": { "enabled": false },
                  "settings": { "vnext": [{ "address": "vpn.example.org", "port": 443, "users": [{ "id": ID }] }] },
                  "streamSettings": { "network": "tcp", "security": "reality", "tcpSettings": {}, "realitySettings": { "show": false } } },
                { "tag": "direct", "protocol": "freedom" },
            ],
        })
    }

    #[test]
    fn only_the_exit_of_a_profile_is_kept() {
        let rows = rows(&profile("🇩🇪 Berlin").to_string(), &codes(&["DE"])).unwrap();
        let exits = rows[0].profile["outbounds"].as_array().unwrap();
        assert_eq!(
            (exits.len(), rows[0].profile.as_object().unwrap().len()),
            (1, 1)
        );
        let exit = &exits[0];
        assert!(exit["mux"].is_null() && exit["streamSettings"]["tcpSettings"].is_null());
        assert!(exit["streamSettings"]["realitySettings"]["show"].is_null());
    }

    #[test]
    fn a_balancer_gives_a_location_more_servers() {
        let node = |tag: &str, address: &str| {
            let mut exit = profile("")["outbounds"][0].clone();
            exit["tag"] = json!(tag);
            exit["settings"]["vnext"][0]["address"] = json!(address);
            exit
        };
        let addresses = |balancers: Value| {
            let mut config = profile("🇩🇪 Berlin");
            config["routing"]["balancers"] = balancers;
            config["outbounds"] = json!([
                node("proxy", "a.example.org"),
                node("proxy-2", "b.example.org"),
                { "tag": "proxy-direct", "protocol": "freedom" },
                // The same server twice, and one for something else.
                node("proxy-3", "b.example.org"),
                node("ru", "c.example.org"),
                node("proxy-4", "d.example.org"),
            ]);
            let row = rows(&config.to_string(), &codes(&["DE"]))
                .unwrap()
                .remove(0);
            let address = |profile: &Value| {
                let peer = &profile["outbounds"][0]["settings"]["vnext"][0];
                peer["address"].as_str().unwrap()[..1].to_owned()
            };
            row.profiles().map(address).collect::<String>()
        };
        let main = json!({ "tag": "main", "selector": ["proxy"] });
        let russia = json!({ "tag": "russia", "selector": ["ru"] });
        assert_eq!(addresses(json!([main, russia])), "abd");
        // The main exit may be one that no balancer has.
        assert_eq!(addresses(json!([{ "selector": ["proxy-"] }])), "abd");
        // Without a balancer nobody has said that the others lead to the same place.
        assert_eq!(addresses(json!([])), "a");
        assert_eq!(addresses(json!("a")), "a");

        let mut config = profile("🇩🇪 Berlin");
        config["routing"]["balancers"] = json!([main]);
        let many: Vec<_> = (0..40)
            .map(|i| node("proxy", &format!("n{i}.org")))
            .collect();
        config["outbounds"] = json!(many);
        let row = &rows(&config.to_string(), &codes(&["DE"])).unwrap()[0];
        assert_eq!(row.profiles().count(), NODES);
    }

    #[test]
    fn rows_of_an_older_version_are_read() {
        let row: Row = serde_json::from_value(
            json!({ "name": "Германия", "code": "DE", "profile": { "outbounds": [{}] } }),
        )
        .unwrap();
        assert_eq!(row.profiles().count(), 1);
    }

    #[test]
    fn countries_choose_and_order() {
        let list = json!([
            profile("🇫🇷 Paris"),
            profile("🇩🇪 Berlin"),
            profile("🇩🇪 Berlin"),
            profile("🇺🇸 New York"),
            profile("Rome")
        ]);
        let rows = rows(&list.to_string(), &codes(&["DE", "FR", "de", "IT"])).unwrap();
        let names: Vec<_> = rows.iter().map(|row| row.name.as_str()).collect();
        assert_eq!(
            names,
            ["Германия, Berlin", "Германия, Berlin · 2", "Франция, Paris"]
        );
    }

    #[test]
    fn cities() {
        for (label, code, expected) in [
            ("🇩🇪 Germany Berlin | VLESS", "DE", "Германия, Berlin"),
            ("🇩🇪 Германия, Франкфурт", "DE", "Германия, Франкфурт"),
            ("🇳🇱 NL-1 Reality 10 Gbps", "NL", "Нидерланды"),
            ("🇺🇸 USA · New York · Premium", "US", "США, New York"),
            ("🇫🇮", "FI", "Финляндия"),
        ] {
            assert_eq!(name(label, code), expected, "{label}");
        }
    }

    #[test]
    fn links() {
        let link = format!(
            "vless://{ID}@vpn.example.org:443?security=reality&type=xhttp&path=%2Fa&pbk=key&sid=ab&sni=www.example.org&fp=chrome#%F0%9F%87%A9%F0%9F%87%AA%20Berlin"
        );
        let encoded = base64::prelude::BASE64_STANDARD_NO_PAD.encode(format!(
            "{link}\ntrojan://p%40ss@[2001:db8::1]:8443#%F0%9F%87%AB%F0%9F%87%B7"
        ));
        for input in [link.as_str(), &encoded] {
            let rows = rows(input, &codes(&["DE", "FR"])).unwrap();
            let stream = &rows[0].profile["outbounds"][0]["streamSettings"];
            assert_eq!(rows[0].name, "Германия, Berlin");
            assert_eq!(
                (
                    &stream["xhttpSettings"]["path"],
                    &stream["realitySettings"]["publicKey"]
                ),
                (&json!("/a"), &json!("key"))
            );
        }
        let trojan = &rows(&encoded, &codes(&["FR"])).unwrap()[0].profile["outbounds"][0];
        assert_eq!(
            trojan["settings"]["servers"][0],
            json!({ "address": "2001:db8::1", "port": 8443, "password": "p@ss" })
        );
        for bad in [
            "vless://id@h:1?security=none",
            "vless://id@h:1?security=tls&allowInsecure=1",
            "ss://id@h:1",
            "vless://h:1?security=tls",
            "text",
        ] {
            assert!(from_link(bad).is_none(), "{bad}");
        }
    }

    #[test]
    fn wrappers() {
        let servers = json!({ "servers": [{ "city": "Берлин", "config": profile("🇩🇪 x") }, { "config": profile("🇩🇪 y").to_string() }] });
        assert_eq!(
            rows(&servers.to_string(), &codes(&["DE"])).unwrap()[0].name,
            "Германия, Берлин"
        );
        assert_eq!(
            rows(
                &json!({ "data": { "response": servers } }).to_string(),
                &codes(&["DE"])
            )
            .unwrap()
            .len(),
            2
        );
    }

    #[test]
    fn problems() {
        let mut dead = profile("🇩🇪 Limit reached");
        dead["outbounds"][0]["settings"]["vnext"][0]["address"] = json!("127.0.0.1");
        dead["outbounds"][0]["streamSettings"]["security"] = json!("none");
        assert_eq!(
            rows(&json!([dead]).to_string(), &codes(&["DE"])).unwrap_err(),
            Problem::Placeholder
        );
        for empty in ["", "[]", "{", "0", "null", "???"] {
            assert_eq!(
                rows(empty, &codes(&["DE"])).unwrap_err(),
                Problem::NoProfiles,
                "{empty}"
            );
        }
        assert_eq!(
            rows(&profile("🇩🇪").to_string(), &codes(&["FR"])).unwrap_err(),
            Problem::NoMatch
        );
        // Nesting without end must not exhaust the stack.
        let deep = "[".repeat(100_000);
        assert_eq!(
            rows(&deep, &codes(&["DE"])).unwrap_err(),
            Problem::NoProfiles
        );
    }
}
