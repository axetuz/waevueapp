//! Servers as the core takes them: with an address instead of a name. The core never asks for names itself.

use crate::sha256;
use serde_json::{Value, json};
use std::{
    collections::{HashMap, HashSet},
    net::{IpAddr, Ipv6Addr, ToSocketAddrs},
    sync::{Mutex, mpsc},
    time::Duration,
};

/// The addresses found so far. While the VPN is on, names are asked for through it, and when its server is
/// dead they cannot be found: then the last known address helps to leave that server.
#[derive(Default)]
pub struct Resolver(Mutex<HashMap<String, IpAddr>>);

fn peer(profile: &mut Value) -> Option<&mut Value> {
    let settings = profile.pointer_mut("/outbounds/0/settings")?;
    let list = ["vnext", "servers"]
        .into_iter()
        .find(|list| settings[*list].is_array());
    match list {
        Some(list) => settings.get_mut(list)?.get_mut(0),
        None => Some(settings),
    }
}

impl Resolver {
    /// The profile with the address of its server. Blocks while the system looks the name up.
    pub fn prepare(&self, profile: &Value) -> Option<Value> {
        self.fill(profile, |host| self.find(host))
    }

    /// A copy for the check by the core, with an address for documentation.
    pub fn sample(profile: &Value) -> Option<Value> {
        Self::default().fill(profile, |_| "192.0.2.1".parse().ok())
    }

    fn fill(&self, profile: &Value, find: impl Fn(&str) -> Option<IpAddr>) -> Option<Value> {
        let mut profile = profile.clone();
        let address = peer(&mut profile)?["address"].as_str()?.to_owned();
        if address.parse::<IpAddr>().is_ok() {
            return Some(profile);
        }
        let host = ascii_host(&address)?;
        let ip = find(&host)?;
        // The name goes into the certificate check, as it is no longer in the address.
        let stream = profile.pointer_mut("/outbounds/0/streamSettings")?;
        let key = format!("{}Settings", stream["security"].as_str()?);
        let security = stream
            .as_object_mut()?
            .entry(key)
            .or_insert_with(|| json!({}));
        if security["serverName"].as_str().unwrap_or("").is_empty() {
            security["serverName"] = json!(host);
        }
        peer(&mut profile)?["address"] = json!(ip.to_string());
        Some(profile)
    }

    fn find(&self, host: &str) -> Option<IpAddr> {
        let found = lookup(host, Duration::from_secs(4));
        let mut known = self.0.lock().ok()?;
        if let Some(ip) = found {
            known.insert(host.into(), ip);
        }
        known.get(host).copied()
    }

    /// Looks the names of all servers up ahead of time.
    pub fn learn<'a>(&self, profiles: impl Iterator<Item = &'a Value>) {
        let mut hosts = HashSet::new();
        for profile in profiles {
            let mut profile = profile.clone();
            let address =
                peer(&mut profile).and_then(|peer| peer["address"].as_str().map(String::from));
            hosts.extend(
                address
                    .filter(|host| host.parse::<IpAddr>().is_err())
                    .and_then(|host| ascii_host(&host)),
            );
        }
        let hosts: Vec<_> = hosts.into_iter().collect();
        for group in hosts.chunks(8) {
            std::thread::scope(|scope| {
                for host in group {
                    scope.spawn(|| self.find(host));
                }
            });
        }
    }
}

/// The lookup of the system has no time limit of its own.
fn lookup(host: &str, limit: Duration) -> Option<IpAddr> {
    let (sender, receiver) = mpsc::channel();
    let target = (host.to_owned(), 443);
    std::thread::spawn(move || {
        let list: Vec<IpAddr> = target
            .to_socket_addrs()
            .map(|all| all.map(|a| a.ip()).collect())
            .unwrap_or_default();
        let _ = sender.send(list);
    });
    let list = receiver.recv_timeout(limit).ok()?;
    let mut public = list.into_iter().filter(|ip| is_public(*ip));
    let first = public.next()?;
    // IPv4 works in more networks.
    Some(if first.is_ipv4() {
        first
    } else {
        public.find(IpAddr::is_ipv4).unwrap_or(first)
    })
}

/// A DNS answer must not lead to the local network or to this computer.
pub fn is_public(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(ip) => {
            let [a, b, ..] = ip.octets();
            !(ip.is_private()
                || ip.is_link_local()
                || a == 0
                || a == 127
                || a >= 224
                || a == 100 && (64..128).contains(&b))
        }
        IpAddr::V6(ip) => match ip.to_ipv4_mapped() {
            Some(ip) => is_public(ip.into()),
            None => ip != Ipv6Addr::UNSPECIFIED && ip.segments()[0] & 0xe000 == 0x2000,
        },
    }
}

/// The name in ASCII, as DNS and certificates have it.
pub fn ascii_host(name: &str) -> Option<String> {
    match url::Host::parse(name).ok()? {
        url::Host::Domain(host)
            if host.contains('.') && !host.ends_with('.') && host.len() <= 253 =>
        {
            Some(host)
        }
        _ => None,
    }
}

/// How a server is reached: the protocol, the transport and the security, in the words of Xray.
pub fn method(profile: &Value) -> [String; 3] {
    let exit = &profile["outbounds"][0];
    let stream = &exit["streamSettings"];
    let word = |value: &Value| value.as_str().unwrap_or("").to_owned();
    let network = match word(&stream["network"]) {
        network if matches!(network.as_str(), "" | "raw") => "tcp".into(),
        network => network,
    };
    [word(&exit["protocol"]), network, word(&stream["security"])]
}

/// What a server is known by from one refresh of the subscription to the next: by where it is and how it is
/// reached. The keys, the tag and the place in the list may change. It does not tell the address.
pub fn id(profile: &Value) -> String {
    let mut copy = profile.clone();
    let peer = peer(&mut copy).cloned().unwrap_or_default();
    let method = method(profile);
    let stream = &profile["outbounds"][0]["streamSettings"];
    let transport = &stream[format!("{}Settings", method[1])];
    // Behind one address these may lead to different servers.
    let way = [
        &stream[format!("{}Settings", method[2])]["serverName"],
        &transport["host"],
        &transport["path"],
        &transport["serviceName"],
    ];
    let text = json!([method, peer["address"], peer["port"], way]).to_string();
    sha256(&text)[..16].to_owned()
}

/// Which servers to try for the automatic choice, by position: the measured ones from the fastest, then one
/// of each kind, then the rest.
pub fn candidates(servers: &[(Option<i64>, &Value)]) -> Vec<usize> {
    let mut known: Vec<(i64, usize)> = Vec::new();
    let (mut fresh, mut rest) = (Vec::new(), Vec::new());
    let mut methods = HashSet::new();
    for (i, (ping, profile)) in servers.iter().enumerate() {
        match ping {
            Some(ms) if *ms > 0 => known.push((*ms, i)),
            Some(_) => rest.push(i),
            // Of those that are not measured yet, different ways are tried first.
            None if methods.insert(method(profile)) => fresh.push(i),
            None => rest.push(i),
        }
    }
    known.sort();
    known
        .into_iter()
        .map(|(_, i)| i)
        .chain(fresh)
        .chain(rest)
        .take(6)
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn profile(address: &str) -> Value {
        json!({ "outbounds": [{ "protocol": "vless", "settings": { "vnext": [{ "address": address, "port": 443 }] },
            "streamSettings": { "network": "tcp", "security": "tls" } }] })
    }

    #[test]
    fn a_name_becomes_an_address() {
        let ready = Resolver::sample(&profile("Пример.рф")).unwrap();
        let exit = &ready["outbounds"][0];
        assert_eq!(exit["settings"]["vnext"][0]["address"], "192.0.2.1");
        assert_eq!(
            exit["streamSettings"]["tlsSettings"]["serverName"],
            "xn--e1afmkfd.xn--p1ai"
        );
        assert_eq!(
            Resolver::sample(&profile("203.0.113.5")).unwrap(),
            profile("203.0.113.5")
        );
        for bad in ["", "localhost", "a b.org", "host."] {
            assert!(Resolver::sample(&profile(bad)).is_none(), "{bad}");
        }
        assert!(Resolver::sample(&json!({})).is_none());
    }

    #[test]
    fn hysteria_has_its_address_in_the_settings() {
        let profile = json!({ "outbounds": [{ "protocol": "hysteria", "settings": { "address": "h.example.org", "port": 1 },
            "streamSettings": { "security": "tls" } }] });
        assert_eq!(
            Resolver::sample(&profile).unwrap()["outbounds"][0]["settings"]["address"],
            "192.0.2.1"
        );
    }

    #[test]
    fn a_server_is_known_again() {
        let server = profile("a.example.org");
        let known = id(&server);
        assert!(known.len() == 16 && id(&profile("b.example.org")) != known);
        let mut same = server.clone();
        same["outbounds"][0]["tag"] = json!("proxy-7");
        same["outbounds"][0]["settings"]["vnext"][0]["users"] = json!([{ "id": "new" }]);
        same["outbounds"][0]["streamSettings"]["network"] = json!("raw");
        assert_eq!(id(&same), known);
        let other = |name: &str, host: &str, path: &str| {
            let mut server = server.clone();
            server["outbounds"][0]["streamSettings"] = json!({ "network": "ws", "security": "tls",
                "tlsSettings": { "serverName": name }, "wsSettings": { "host": host, "path": path } });
            id(&server)
        };
        let all = [
            known,
            other("a", "a", "/a"),
            other("b", "a", "/a"),
            other("a", "b", "/a"),
            other("a", "a", "/b"),
        ];
        assert_eq!(all.iter().collect::<HashSet<_>>().len(), all.len());
        assert_eq!(id(&json!({})).len(), 16);
    }

    #[test]
    fn local_addresses_are_not_servers() {
        for ip in [
            "10.0.0.1",
            "127.0.0.1",
            "192.168.1.1",
            "100.64.0.1",
            "0.0.0.0",
            "224.0.0.1",
            "::1",
            "::",
            "fd00::1",
            "fe80::1",
            "::ffff:10.0.0.1",
        ] {
            assert!(!is_public(ip.parse().unwrap()), "{ip}");
        }
        for ip in [
            "1.1.1.1",
            "100.128.0.1",
            "2606:4700::1111",
            "::ffff:8.8.8.8",
        ] {
            assert!(is_public(ip.parse().unwrap()), "{ip}");
        }
    }

    #[test]
    fn order_of_candidates() {
        let (tcp, mut ws) = (profile("a.org"), profile("b.org"));
        ws["outbounds"][0]["streamSettings"]["network"] = json!("ws");
        let list = [
            (Some(90), &tcp),
            (Some(-1), &tcp),
            (None, &tcp),
            (None, &tcp),
            (None, &ws),
            (Some(30), &tcp),
            (None, &tcp),
        ];
        assert_eq!(candidates(&list), [5, 0, 2, 4, 1, 3]);
        assert!(candidates(&[]).is_empty());
    }
}
