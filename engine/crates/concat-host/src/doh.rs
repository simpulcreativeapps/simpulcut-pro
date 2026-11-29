// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Simpul Project (Simpul Creative Apps)

//! Name lookups that survive a network whose DNS cannot find our hosts.
//!
//! Some ISPs' resolvers answer nothing for raw.githubusercontent.com or the
//! GitHub and Hugging Face download hosts ("Unable to resolve host"), or
//! answer with a blocked address (0.0.0.0, 127.x, a private range). The
//! system's lookup is asked first, as always; when it finds nothing usable,
//! DNS-over-HTTPS is asked instead - Cloudflare, then Google - reached by IP
//! address so that no lookup is needed to reach them.
//!
//! Only the address comes from here. ureq still connects to the real host
//! name, so rustls still sends it (SNI) and still checks the certificate
//! against it: a wrong answer can make a connection fail, never trust a
//! different server.

use std::collections::HashMap;
use std::io;
use std::net::{IpAddr, SocketAddr, ToSocketAddrs};
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};

/// The DNS-over-HTTPS JSON endpoints, by IP literal, in the order asked.
pub const ENDPOINTS: [&str; 4] = [
    "https://1.1.1.1/dns-query",
    "https://8.8.8.8/resolve",
    "https://1.0.0.1/dns-query",
    "https://8.8.4.4/resolve",
];

/// The system's lookup of a `host:port`.
pub type SystemLookup = dyn Fn(&str) -> io::Result<Vec<SocketAddr>> + Send + Sync;
/// One DNS-over-HTTPS question: endpoint and name to the JSON answer.
pub type Ask = dyn Fn(&str, &str) -> Result<String, String> + Send + Sync;
/// The clock, swappable in tests.
pub type Clock = dyn Fn() -> Instant + Send + Sync;

/// The system's lookup with DNS-over-HTTPS behind it, and a cache of what
/// DNS-over-HTTPS found, kept for its TTL.
pub struct Resolver {
    system: Box<SystemLookup>,
    ask: Box<Ask>,
    now: Box<Clock>,
    cache: Mutex<HashMap<String, (Vec<IpAddr>, Instant)>>,
}

/// The A records of a DNS-over-HTTPS JSON answer and the shortest TTL among
/// them, in seconds (kept between 30 s and an hour); `None` for a failed
/// lookup or one with no address. Cloudflare's `application/dns-json` and
/// Google's `/resolve` answer alike: `{"Status":0,"Answer":[{"type":1,
/// "TTL":300,"data":"1.2.3.4"}]}`; CNAMEs in the chain (type 5) are skipped.
pub fn parse_answer(body: &str) -> Option<(Vec<IpAddr>, u64)> {
    let json: serde_json::Value = serde_json::from_str(body).ok()?;
    if json.get("Status")?.as_i64()? != 0 {
        return None;
    }
    let mut addresses = Vec::new();
    let mut ttl = u64::MAX;
    for answer in json.get("Answer")?.as_array()? {
        if answer.get("type").and_then(|t| t.as_i64()) != Some(1) {
            continue;
        }
        let Some(ip) = answer
            .get("data")
            .and_then(|d| d.as_str())
            .and_then(|d| d.parse::<std::net::Ipv4Addr>().ok())
        else {
            continue;
        };
        addresses.push(IpAddr::V4(ip));
        ttl = ttl.min(answer.get("TTL").and_then(|t| t.as_u64()).unwrap_or(300));
    }
    if addresses.is_empty() {
        return None;
    }
    Some((addresses, ttl.clamp(30, 3600)))
}

/// An address a public host never really has: what a filtering resolver
/// answers instead of the truth.
pub fn is_sinkhole(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => {
            let [a, b, ..] = v4.octets();
            v4.is_unspecified()
                || v4.is_loopback()
                || v4.is_private()
                || v4.is_link_local()
                || v4.is_multicast()
                || v4.is_broadcast()
                // 100.64.0.0/10, carrier-grade NAT space some ISPs point blocked names at
                || (a == 100 && (b & 0xc0) == 64)
        }
        IpAddr::V6(v6) => {
            let first = v6.segments()[0];
            v6.is_unspecified()
                || v6.is_loopback()
                || v6.is_multicast()
                || (first & 0xfe00) == 0xfc00
                || (first & 0xffc0) == 0xfe80
                || v6.to_ipv4_mapped().is_some_and(|v4| is_sinkhole(IpAddr::V4(v4)))
        }
    }
}

/// `host:port` split; the host without IPv6 brackets.
fn split(netloc: &str) -> Option<(&str, u16)> {
    let (host, port) = netloc.rsplit_once(':')?;
    let port = port.parse().ok()?;
    Some((host.trim_start_matches('[').trim_end_matches(']'), port))
}

impl Resolver {
    /// A resolver over `system`, asking DNS-over-HTTPS through `ask`, with `now` as its clock.
    pub fn new(system: Box<SystemLookup>, ask: Box<Ask>, now: Box<Clock>) -> Self {
        Self {
            system,
            ask,
            now,
            cache: Mutex::new(HashMap::new()),
        }
    }

    /// The addresses for `netloc` (`host:port`): the system's when they are
    /// real, else DNS-over-HTTPS's, else the system's error.
    pub fn resolve(&self, netloc: &str) -> io::Result<Vec<SocketAddr>> {
        let Some((host, port)) = split(netloc) else {
            return (self.system)(netloc);
        };
        if host.parse::<IpAddr>().is_ok() {
            return (self.system)(netloc);
        }
        let key = host.to_ascii_lowercase();
        if let Some(found) = self.cached(&key) {
            return Ok(found.into_iter().map(|ip| SocketAddr::new(ip, port)).collect());
        }
        let system = (self.system)(netloc);
        let why = match &system {
            Ok(addresses) => {
                let usable: Vec<SocketAddr> = addresses
                    .iter()
                    .copied()
                    .filter(|a| !is_sinkhole(a.ip()))
                    .collect();
                if !usable.is_empty() {
                    return Ok(usable);
                }
                format!("blocked answer {addresses:?}")
            }
            Err(error) => error.to_string(),
        };
        for endpoint in ENDPOINTS {
            let Ok(body) = (self.ask)(endpoint, &key) else {
                continue;
            };
            let Some((ips, ttl)) = parse_answer(&body) else {
                continue;
            };
            let ips: Vec<IpAddr> = ips.into_iter().filter(|ip| !is_sinkhole(*ip)).collect();
            if ips.is_empty() {
                continue;
            }
            log::warn!("network: {host}: the system's lookup failed ({why}); found by DNS-over-HTTPS");
            let until = (self.now)() + Duration::from_secs(ttl);
            if let Ok(mut cache) = self.cache.lock() {
                cache.insert(key.clone(), (ips.clone(), until));
            }
            return Ok(ips.into_iter().map(|ip| SocketAddr::new(ip, port)).collect());
        }
        match system {
            Err(error) => Err(error),
            Ok(_) => Err(io::Error::new(
                io::ErrorKind::NotFound,
                format!("{host}: only blocked addresses ({why}), and DNS-over-HTTPS found nothing"),
            )),
        }
    }

    fn cached(&self, key: &str) -> Option<Vec<IpAddr>> {
        let mut cache = self.cache.lock().ok()?;
        let (ips, until) = cache.get(key)?;
        if (self.now)() >= *until {
            cache.remove(key);
            return None;
        }
        Some(ips.clone())
    }
}

/// The resolver every agent shares: the system's lookup, and DNS-over-HTTPS
/// through an agent of its own (IP literals, so it never looks anything up,
/// and no redirects). Its TLS is ureq's: the shipped roots alone, so a
/// network that re-signs HTTPS cannot forge an answer either.
pub fn shared() -> &'static Resolver {
    static RESOLVER: OnceLock<Resolver> = OnceLock::new();
    RESOLVER.get_or_init(|| {
        let agent = ureq::AgentBuilder::new()
            .timeout_connect(Duration::from_secs(5))
            .timeout(Duration::from_secs(8))
            .redirects(0)
            .build();
        Resolver::new(
            Box::new(|netloc: &str| netloc.to_socket_addrs().map(|a| a.collect())),
            Box::new(move |endpoint: &str, host: &str| {
                agent
                    .get(endpoint)
                    .query("name", host)
                    .query("type", "A")
                    .set("Accept", "application/dns-json")
                    .call()
                    .map_err(|e| e.to_string())?
                    .into_string()
                    .map_err(|e| e.to_string())
            }),
            Box::new(Instant::now),
        )
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::Arc;

    const ANSWER: &str = r#"{"Status":0,"Answer":[
        {"name":"raw.githubusercontent.com","type":5,"TTL":3000,"data":"github.map.fastly.net."},
        {"name":"github.map.fastly.net","type":1,"TTL":120,"data":"185.199.108.133"},
        {"name":"github.map.fastly.net","type":1,"TTL":90,"data":"185.199.109.133"}]}"#;

    fn ip(s: &str) -> IpAddr {
        s.parse().unwrap()
    }

    fn not_found(netloc: &str) -> io::Result<Vec<SocketAddr>> {
        Err(io::Error::new(io::ErrorKind::Other, format!("failed to lookup address information: {netloc}")))
    }

    #[test]
    fn the_answer_gives_the_a_records_and_the_shortest_ttl() {
        let (ips, ttl) = parse_answer(ANSWER).unwrap();
        assert_eq!(ips, vec![ip("185.199.108.133"), ip("185.199.109.133")]);
        assert_eq!(ttl, 90);
        assert!(parse_answer(r#"{"Status":3}"#).is_none());
        assert!(parse_answer("nonsense").is_none());
        assert_eq!(parse_answer(r#"{"Status":0,"Answer":[{"type":1,"TTL":1,"data":"1.2.3.4"}]}"#).unwrap().1, 30);
    }

    #[test]
    fn blocked_addresses_are_sinkholes() {
        for s in ["0.0.0.0", "127.0.0.1", "10.1.2.3", "192.168.0.1", "172.20.0.1", "169.254.0.9", "100.64.1.1", "::1", "fd00::1", "fe80::1", "::ffff:127.0.0.1"] {
            assert!(is_sinkhole(ip(s)), "{s}");
        }
        for s in ["185.199.108.133", "140.82.112.4", "100.128.0.1", "2606:4700::6810:84e5"] {
            assert!(!is_sinkhole(ip(s)), "{s}");
        }
    }

    #[test]
    fn a_real_system_answer_is_used_without_asking() {
        let r = Resolver::new(
            Box::new(|_: &str| Ok(vec!["140.82.112.4:443".parse().unwrap()])),
            Box::new(|_: &str, _: &str| panic!("DNS-over-HTTPS must not be asked")),
            Box::new(Instant::now),
        );
        assert_eq!(r.resolve("github.com:443").unwrap(), vec!["140.82.112.4:443".parse().unwrap()]);
    }

    #[test]
    fn a_name_the_system_cannot_find_is_found_by_dns_over_https() {
        let asked = Arc::new(Mutex::new(Vec::new()));
        let log = Arc::clone(&asked);
        let r = Resolver::new(
            Box::new(not_found),
            Box::new(move |endpoint: &str, host: &str| {
                log.lock().unwrap().push((endpoint.to_owned(), host.to_owned()));
                Ok(ANSWER.to_owned())
            }),
            Box::new(Instant::now),
        );
        let got = r.resolve("raw.githubusercontent.com:443").unwrap();
        assert_eq!(got[0], "185.199.108.133:443".parse().unwrap());
        assert_eq!(
            *asked.lock().unwrap(),
            vec![("https://1.1.1.1/dns-query".to_owned(), "raw.githubusercontent.com".to_owned())]
        );
    }

    #[test]
    fn a_sinkholed_answer_falls_back_past_a_failing_provider() {
        let r = Resolver::new(
            Box::new(|_: &str| Ok(vec!["0.0.0.0:443".parse().unwrap()])),
            Box::new(|endpoint: &str, _: &str| {
                if endpoint.contains("1.1.1.1") {
                    Err("blocked".to_owned())
                } else {
                    Ok(ANSWER.to_owned())
                }
            }),
            Box::new(Instant::now),
        );
        assert_eq!(r.resolve("huggingface.co:443").unwrap()[0].ip(), ip("185.199.108.133"));
    }

    #[test]
    fn what_was_found_is_cached_for_its_ttl() {
        let asks = Arc::new(AtomicUsize::new(0));
        let counter = Arc::clone(&asks);
        let start = Instant::now();
        let offset = Arc::new(Mutex::new(Duration::ZERO));
        let clock = Arc::clone(&offset);
        let r = Resolver::new(
            Box::new(not_found),
            Box::new(move |_: &str, _: &str| {
                counter.fetch_add(1, Ordering::SeqCst);
                Ok(ANSWER.to_owned())
            }),
            Box::new(move || start + *clock.lock().unwrap()),
        );
        r.resolve("objects.githubusercontent.com:443").unwrap();
        *offset.lock().unwrap() = Duration::from_secs(89);
        r.resolve("objects.githubusercontent.com:443").unwrap();
        assert_eq!(asks.load(Ordering::SeqCst), 1);
        *offset.lock().unwrap() = Duration::from_secs(90);
        r.resolve("objects.githubusercontent.com:443").unwrap();
        assert_eq!(asks.load(Ordering::SeqCst), 2);
    }

    #[test]
    fn nothing_found_anywhere_keeps_the_system_error() {
        let r = Resolver::new(
            Box::new(not_found),
            Box::new(|_: &str, _: &str| Ok(r#"{"Status":3}"#.to_owned())),
            Box::new(Instant::now),
        );
        let error = r.resolve("nope.invalid:443").unwrap_err();
        assert!(error.to_string().contains("failed to lookup"));
    }

    #[test]
    fn ip_literals_go_straight_to_the_system() {
        let r = Resolver::new(
            Box::new(|n: &str| n.to_socket_addrs().map(|a| a.collect())),
            Box::new(|_: &str, _: &str| panic!("not asked")),
            Box::new(Instant::now),
        );
        assert_eq!(r.resolve("1.1.1.1:443").unwrap()[0].ip(), ip("1.1.1.1"));
        assert_eq!(r.resolve("[::1]:443").unwrap()[0].ip(), ip("::1"));
    }
}
