//! What the user has chosen. Nothing secret, so a plain file.

use crate::{server::is_public, vault::write_private};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{collections::BTreeMap, fs, io, net::IpAddr, path::Path};
use waevue_ipc::{AppRoute, AppRule, Core};

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    /// The name of the chosen server. None is the automatic choice.
    pub server: Option<String>,
    /// Which server of a location is taken, by the name of the location and `server::id`. Of a location that
    /// is not here it is the fastest one.
    pub nodes: BTreeMap<String, String>,
    /// The names of the servers that the traffic goes through one after another, the entry first.
    pub chain: Vec<String>,
    /// Whether the chain is chosen, and not `server`.
    pub chained: bool,
    /// Windows: nothing leaves outside the tunnel but for the local network.
    pub strict: bool,
    pub ads: bool,
    /// The built-in routes, bits as in android/backend/routes.go: 1 everything through the VPN and nothing
    /// else, 2 the local network directly, 4 Russia directly, 8 the local network blocked.
    pub mask: u8,
    pub ipv6: Ipv6,
    pub dns: Dns,
    /// The two servers of `Dns::Own`.
    pub servers: Vec<String>,
    pub rules: Rules,
    /// Of single programs, with their paths.
    pub apps: Vec<AppRule>,
    pub core: Core,
    pub mtu: u16,
    pub ping: Ping,
    /// Minutes between two refreshes of the servers, 0 is by hand.
    pub refresh: u16,
    /// Whether the app connects by itself when it starts.
    pub connect: bool,
    pub close: Close,
    /// Whether an app that the system has started shows no window.
    pub hidden: bool,
    pub animations: bool,
    /// When the background of the first screen moves. Without `animations` it never does.
    pub waves: Waves,
    pub waves_speed: Speed,
    /// Whether the app looks for a new version by itself.
    pub updates: bool,
}

/// Whether addresses of IPv6 go through the VPN. What does not is blocked, or it would go past it.
#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Ipv6 {
    /// When the server has shown that it reaches them.
    Auto,
    On,
    Off,
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Dns {
    Cloudflare,
    Quad9,
    Own,
}

/// How the servers are measured.
#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Ping {
    /// A handshake with a site through the server, several servers at once.
    Proxy,
    /// The same, one after another: slower and more exact.
    Each,
    /// A connection to the server itself.
    Direct,
}

/// What closing the window does.
#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Close {
    /// Until 1.0.2 there was also "vpn": the tray while the VPN is on.
    #[serde(alias = "vpn")]
    Tray,
    Quit,
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Waves {
    Always,
    /// While the VPN is on or being turned on.
    Connected,
    Never,
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Speed {
    Slow,
    Normal,
    Fast,
}

/// The rules of the user, one on a line, see routes.rs.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Rules {
    pub block: String,
    pub vpn: String,
    pub direct: String,
}

/// Where a rule sends what it is about.
#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Group {
    Block,
    Vpn,
    Direct,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            server: None,
            nodes: BTreeMap::new(),
            chain: Vec::new(),
            chained: false,
            strict: true,
            ads: false,
            mask: 1,
            ipv6: Ipv6::Auto,
            dns: Dns::Cloudflare,
            servers: Vec::new(),
            rules: Rules::default(),
            apps: Vec::new(),
            core: Core::Xray,
            mtu: 1400,
            ping: Ping::Proxy,
            refresh: 15,
            connect: false,
            close: Close::Tray,
            hidden: false,
            animations: true,
            waves: Waves::Always,
            waves_speed: Speed::Normal,
            updates: true,
        }
    }
}

const MTU: &[u16] = &[1280, 1360, 1400, 1420, 1500];
const REFRESH: &[u16] = &[0, 15, 60, 360];
const APPS: usize = 500;
pub const HOPS: usize = 32;

impl Settings {
    /// A file that cannot be read gives the defaults, which are the safe choice.
    pub fn load(path: &Path) -> Self {
        fs::read(path)
            .ok()
            .and_then(|raw| serde_json::from_slice(&raw).ok())
            .map(Self::read)
            .unwrap_or_default()
    }

    fn read(mut file: Value) -> Self {
        // Until 1.0.1 there was only a switch for the Russian sites.
        if file["mask"].is_null() && file["russia"] == true {
            file["mask"] = 4.into();
        }
        // Until 1.0.6 it was a switch, off unless the user had turned it on.
        if let Some(on) = file["ipv6"].as_bool() {
            file["ipv6"] = if on { "on" } else { "auto" }.into();
        }
        let mut settings: Self = serde_json::from_value(file).unwrap_or_default();
        settings.repair();
        settings
    }

    /// Puts the default in place of a number that is not on offer.
    fn repair(&mut self) {
        let good = Self::default();
        if !(1..16).contains(&self.mask) || self.mask & 1 != 0 {
            self.mask = 1;
        }
        if !MTU.contains(&self.mtu) {
            self.mtu = good.mtu;
        }
        if !REFRESH.contains(&self.refresh) {
            self.refresh = good.refresh;
        }
        self.chained &= self.chain.len() > 1;
        self.rules.tidy();
    }

    pub fn store(&self, path: &Path) -> io::Result<()> {
        write_private(path, &serde_json::to_vec_pretty(self)?)
    }

    pub fn dns_servers(&self) -> Vec<String> {
        let list: &[&str] = match self.dns {
            Dns::Own if !self.servers.is_empty() => return self.servers.clone(),
            Dns::Quad9 => &["9.9.9.9", "149.112.112.112"],
            _ => &["1.1.1.1", "1.0.0.1"],
        };
        list.iter().map(|server| server.to_string()).collect()
    }

    /// Checks what came from the page.
    pub fn clean(&mut self) -> Result<(), String> {
        self.servers = self
            .servers
            .iter()
            .map(|s| s.trim().to_owned())
            .filter(|s| !s.is_empty())
            .collect();
        self.servers.dedup();
        for server in &self.servers {
            let Ok(ip) = server.parse::<IpAddr>() else {
                return Err(format!(
                    "Проверьте адрес DNS «{server}». Нужен IP-адрес, без порта и ссылок."
                ));
            };
            // A computer reaches its local network past the tunnel, unlike a phone.
            if !is_public(ip) {
                return Err(format!(
                    "DNS «{server}» находится в локальной сети: запросы шли бы мимо VPN. Укажите публичный адрес."
                ));
            }
        }
        // Where there may be no IPv6 in the tunnel, a server with such an address may not be reached.
        let six = self.ipv6 == Ipv6::On;
        if self.dns == Dns::Own && !self.servers.iter().any(|s| six || !s.contains(':')) {
            return Err("Укажите хотя бы один IPv4-адрес DNS".into());
        }
        if self.servers.len() > 2 {
            return Err("Можно указать не больше двух серверов DNS".into());
        }
        self.repair();
        Ok(())
    }

    /// Takes the decision about a program over; one without any is forgotten.
    pub fn set_app(&mut self, rule: AppRule) -> Result<(), String> {
        if rule.app.is_empty() || rule.app.len() > 4096 {
            return Err("Программа не определена".into());
        }
        let plain = rule.route == AppRoute::Rules && rule.down == 0 && rule.up == 0;
        self.apps.retain(|other| other.app != rule.app);
        if plain {
            return Ok(());
        }
        if self.apps.len() >= APPS {
            return Err(format!("Максимум {APPS} программ с правилами"));
        }
        self.apps.push(rule);
        Ok(())
    }

    /// Checks a chain of servers against those there are.
    pub fn set_chain(&mut self, names: Vec<String>, known: &[&str]) -> Result<(), String> {
        if names.len() < 2 {
            return Err("Выберите минимум два сервера".into());
        }
        if names.len() > HOPS {
            return Err(format!("Максимум {HOPS} серверов в цепочке"));
        }
        for (i, name) in names.iter().enumerate() {
            if !known.contains(&name.as_str()) {
                return Err(format!("Сервера «{name}» больше нет в списке"));
            }
            if names[..i].contains(name) {
                return Err(format!("Сервер «{name}» уже есть в цепочке"));
            }
        }
        (self.chain, self.chained) = (names, true);
        Ok(())
    }

    /// Whether a tunnel with the other settings would be another one.
    pub fn same_tunnel(&self, other: &Self) -> bool {
        let key = |s: &Self| {
            (
                (s.strict, s.ads, s.mask, s.ipv6, s.core, s.mtu),
                s.dns_servers(),
                s.rules.clone(),
            )
        };
        key(self) == key(other)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn files() {
        let path =
            std::env::temp_dir().join(format!("waevue-settings-{}.json", std::process::id()));
        let settings = Settings {
            server: Some("Германия".into()),
            nodes: BTreeMap::from([("Германия".into(), "0123456789abcdef".into())]),
            strict: false,
            core: Core::Mihomo,
            apps: vec![AppRule {
                app: "/bin/a".into(),
                route: AppRoute::Direct,
                ..AppRule::default()
            }],
            ..Settings::default()
        };
        settings.store(&path).unwrap();
        assert_eq!(Settings::load(&path), settings);
        let read = |text: &str| {
            fs::write(&path, text).unwrap();
            Settings::load(&path)
        };
        assert_eq!(
            read(r#"{"ads":true,"unknown":1}"#),
            Settings {
                ads: true,
                ..Settings::default()
            }
        );
        assert_eq!(read(r#"{"ads":true,"close":"vpn"}"#).close, Close::Tray);
        assert_eq!(read(r#"{"close":"quit"}"#).close, Close::Quit);
        // The file of 1.0.6.
        assert_eq!(read(r#"{"ads":true,"ipv6":true}"#).ipv6, Ipv6::On);
        let old = read(r#"{"ads":true,"ipv6":false}"#);
        assert!(old.ads && old.ipv6 == Ipv6::Auto);
        assert_eq!(read(r#"{"ipv6":"off"}"#).ipv6, Ipv6::Off);
        // The file of 1.0.1.
        assert_eq!(read(r#"{"russia":true}"#).mask, 4);
        assert_eq!(read(r#"{"russia":false}"#).mask, 1);
        assert_eq!(read(r#"{"russia":true,"mask":2}"#).mask, 2);
        assert_eq!(
            read(r#"{"mask":7,"mtu":9000,"refresh":1,"chained":true}"#),
            Settings::default()
        );
        assert_eq!(read("broken"), Settings::default());
        fs::remove_file(path).unwrap();
    }

    #[test]
    fn own_dns() {
        let with = |list: &[&str]| {
            let servers = list.iter().map(|s| s.to_string()).collect();
            let mut settings = Settings {
                dns: Dns::Own,
                servers,
                ..Settings::default()
            };
            settings.clean().map(|()| settings.dns_servers())
        };
        assert_eq!(with(&[" 8.8.8.8 ", ""]).unwrap(), ["8.8.8.8"]);
        for bad in [
            &[][..],
            &["127.0.0.1"],
            &["192.168.1.1"],
            &["fd00::1"],
            &["dns.google"],
            &["8.8.8.8:53"],
            &["2606:4700::1111"],
            &["1.1.1.1", "8.8.8.8", "9.9.9.9"],
        ] {
            assert!(with(bad).is_err(), "{bad:?}");
        }
    }

    #[test]
    fn programs() {
        let mut settings = Settings::default();
        let rule = |route, down| AppRule {
            app: "a".into(),
            route,
            down,
            up: 0,
        };
        settings.set_app(rule(AppRoute::Direct, 0)).unwrap();
        settings.set_app(rule(AppRoute::Rules, 5)).unwrap();
        assert_eq!(settings.apps, [rule(AppRoute::Rules, 5)]);
        settings.set_app(rule(AppRoute::Rules, 0)).unwrap();
        assert!(settings.apps.is_empty());
        assert!(settings.set_app(AppRule::default()).is_err());
    }

    #[test]
    fn chains() {
        let names = |list: &[&str]| list.iter().map(|s| s.to_string()).collect::<Vec<_>>();
        let known = ["a", "b", "c"];
        let mut settings = Settings::default();
        for bad in [&["a"][..], &["a", "x"], &["a", "b", "a"]] {
            assert!(settings.set_chain(names(bad), &known).is_err(), "{bad:?}");
        }
        settings.set_chain(names(&["c", "a"]), &known).unwrap();
        assert!(settings.chained && settings.chain == ["c", "a"]);
    }

    #[test]
    fn what_needs_a_new_tunnel() {
        let old = Settings::default();
        let mut new = Settings {
            server: Some("a".into()),
            animations: false,
            waves: Waves::Never,
            servers: vec!["8.8.8.8".into()],
            ..old.clone()
        };
        assert!(new.same_tunnel(&old));
        new.mask = 4;
        assert!(!new.same_tunnel(&old));
    }
}
