//! `meshfiles://pair?v=1&alias=<urlenc>&host=<magicdns>&ip=<tailscale_ip>&port=<port>&token=<token>`
//!
//! One strict parser shared by the standalone server (`--print-pair`) and, by mirror,
//! the Android app. Everything is validated; nothing is trusted or silently repaired.

use std::fmt;
use std::net::IpAddr;

pub const SCHEME: &str = "meshfiles";
pub const AUTHORITY: &str = "pair";
pub const VERSION: u32 = 1;
const MAX_LINK_LEN: usize = 2048;
const MAX_ALIAS_CHARS: usize = 64;
const MAX_TOKEN_LEN: usize = 256;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PairingLink {
    pub alias: String,
    /// MagicDNS name (e.g. `pixel.tail1234.ts.net`). Tried first.
    pub host: Option<String>,
    /// Raw Tailscale IP. Fallback when `host` does not resolve.
    pub ip: Option<String>,
    pub port: u16,
    pub token: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PairingError {
    TooLong,
    WrongScheme,
    WrongTarget,
    MissingQuery,
    UnsupportedVersion(String),
    DuplicateParam(String),
    MissingParam(&'static str),
    InvalidPort(String),
    EmptyToken,
    InvalidToken,
    InvalidAlias,
    InvalidHost(String),
    InvalidIp(String),
    NoAddress,
    BadEncoding,
}

impl fmt::Display for PairingError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        use PairingError::*;
        match self {
            TooLong => write!(f, "pairing link is too long"),
            WrongScheme => write!(f, "not a meshfiles:// link"),
            WrongTarget => write!(f, "expected meshfiles://pair"),
            MissingQuery => write!(f, "pairing link has no parameters"),
            UnsupportedVersion(v) => write!(f, "unsupported pairing version: {v}"),
            DuplicateParam(k) => write!(f, "duplicate parameter: {k}"),
            MissingParam(k) => write!(f, "missing parameter: {k}"),
            InvalidPort(p) => write!(f, "invalid port: {p} (expected 1-65535)"),
            EmptyToken => write!(f, "token is empty"),
            InvalidToken => write!(f, "token contains invalid characters or is too long"),
            InvalidAlias => write!(f, "alias is empty, too long or contains control characters"),
            InvalidHost(h) => write!(f, "invalid host: {h}"),
            InvalidIp(i) => write!(f, "invalid IP address: {i}"),
            NoAddress => write!(f, "link needs a host or an ip"),
            BadEncoding => write!(f, "malformed percent-encoding or non-UTF-8 text"),
        }
    }
}

impl std::error::Error for PairingError {}

impl PairingLink {
    /// Builds a validated link. Fails with the same errors `parse` would raise.
    pub fn new(
        alias: &str,
        host: Option<&str>,
        ip: Option<&str>,
        port: u16,
        token: &str,
    ) -> Result<Self, PairingError> {
        let link = PairingLink {
            alias: alias.trim().to_string(),
            host: host.map(|h| h.trim().trim_end_matches('.').to_ascii_lowercase()).filter(|h| !h.is_empty()),
            ip: ip.map(|i| i.trim().to_string()).filter(|i| !i.is_empty()),
            port,
            token: token.trim().to_string(),
        };
        link.validate()?;
        Ok(link)
    }

    pub fn validate(&self) -> Result<(), PairingError> {
        if self.host.is_none() && self.ip.is_none() {
            return Err(PairingError::NoAddress);
        }
        validate_alias(&self.alias)?;
        if self.port == 0 {
            return Err(PairingError::InvalidPort("0".into()));
        }
        validate_token(&self.token)?;
        if let Some(h) = &self.host {
            if !is_valid_host(h) {
                return Err(PairingError::InvalidHost(h.clone()));
            }
        }
        if let Some(i) = &self.ip {
            if i.parse::<IpAddr>().is_err() {
                return Err(PairingError::InvalidIp(i.clone()));
            }
        }
        Ok(())
    }

    pub fn to_uri(&self) -> String {
        let mut uri = format!("{SCHEME}://{AUTHORITY}?v={VERSION}&alias={}", percent_encode(&self.alias));
        if let Some(h) = &self.host {
            uri.push_str(&format!("&host={}", percent_encode(h)));
        }
        if let Some(i) = &self.ip {
            uri.push_str(&format!("&ip={}", percent_encode(i)));
        }
        uri.push_str(&format!("&port={}&token={}", self.port, percent_encode(&self.token)));
        uri
    }

    pub fn parse(raw: &str) -> Result<Self, PairingError> {
        let raw = raw.trim();
        if raw.len() > MAX_LINK_LEN {
            return Err(PairingError::TooLong);
        }
        let (scheme, rest) = raw.split_once("://").ok_or(PairingError::WrongScheme)?;
        if !scheme.eq_ignore_ascii_case(SCHEME) {
            return Err(PairingError::WrongScheme);
        }
        let (target, query) = rest.split_once('?').ok_or(PairingError::MissingQuery)?;
        if !target.trim_end_matches('/').eq_ignore_ascii_case(AUTHORITY) {
            return Err(PairingError::WrongTarget);
        }
        let query = query.split('#').next().unwrap_or("");
        if query.is_empty() {
            return Err(PairingError::MissingQuery);
        }

        let (mut v, mut alias, mut host, mut ip, mut port, mut token) =
            (None, None, None, None, None, None);
        for pair in query.split('&').filter(|p| !p.is_empty()) {
            let (key, value) = pair.split_once('=').unwrap_or((pair, ""));
            let value = percent_decode(value)?;
            let slot = match key {
                "v" => &mut v,
                "alias" => &mut alias,
                "host" => &mut host,
                "ip" => &mut ip,
                "port" => &mut port,
                "token" => &mut token,
                _ => continue, // forward compatible: ignore unknown keys
            };
            if slot.replace(value).is_some() {
                return Err(PairingError::DuplicateParam(key.to_string()));
            }
        }

        let v = v.ok_or(PairingError::MissingParam("v"))?;
        if v != "1" {
            return Err(PairingError::UnsupportedVersion(v));
        }
        let port_raw = port.ok_or(PairingError::MissingParam("port"))?;
        let port: u16 = port_raw
            .parse::<u16>()
            .ok()
            .filter(|p| *p != 0)
            .ok_or_else(|| PairingError::InvalidPort(port_raw.clone()))?;
        let token = token.ok_or(PairingError::MissingParam("token"))?;
        let host = host.filter(|h| !h.trim().is_empty());
        let ip = ip.filter(|i| !i.trim().is_empty());
        // alias is optional: fall back to the host, then the ip.
        let alias = alias
            .filter(|a| !a.trim().is_empty())
            .or_else(|| host.as_ref().map(|h| h.trim().trim_end_matches('.').to_ascii_lowercase()))
            .or_else(|| ip.as_ref().map(|i| i.trim().to_string()))
            .unwrap_or_default();

        PairingLink::new(&alias, host.as_deref(), ip.as_deref(), port, &token)
    }

    /// Base URLs to try, in order: MagicDNS host first, then raw IP.
    pub fn base_urls(&self) -> Vec<String> {
        self.host
            .iter()
            .chain(self.ip.iter())
            .map(|address| {
                if address.contains(':') {
                    format!("http://[{address}]:{}", self.port)
                } else {
                    format!("http://{address}:{}", self.port)
                }
            })
            .collect()
    }
}

fn validate_alias(alias: &str) -> Result<(), PairingError> {
    let n = alias.chars().count();
    if n == 0 || n > MAX_ALIAS_CHARS || alias.chars().any(|c| c.is_control()) {
        return Err(PairingError::InvalidAlias);
    }
    Ok(())
}

fn validate_token(token: &str) -> Result<(), PairingError> {
    if token.trim().is_empty() {
        return Err(PairingError::EmptyToken);
    }
    if token.len() > MAX_TOKEN_LEN || token.chars().any(|c| c.is_control() || c.is_whitespace()) {
        return Err(PairingError::InvalidToken);
    }
    Ok(())
}

/// RFC 1123 hostname (labels of letters/digits/hyphen, 1-63 chars, 253 total) or an IP literal.
pub fn is_valid_host(host: &str) -> bool {
    if host.parse::<IpAddr>().is_ok() {
        return true;
    }
    let host = host.trim_end_matches('.');
    if host.is_empty() || host.len() > 253 {
        return false;
    }
    host.split('.').all(|label| {
        !label.is_empty()
            && label.len() <= 63
            && !label.starts_with('-')
            && !label.ends_with('-')
            && label.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-')
    })
}

/// Percent-encodes everything except RFC 3986 unreserved characters.
pub fn percent_encode(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for b in s.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'.' | b'_' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

/// Decodes `%XX`; also maps `+` to space so links produced by Java's `URLEncoder` parse.
pub fn percent_decode(s: &str) -> Result<String, PairingError> {
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        match bytes[i] {
            b'%' => {
                let hex = bytes.get(i + 1..i + 3).ok_or(PairingError::BadEncoding)?;
                // from_str_radix alone would also accept a sign, as in "%+5".
                if !hex.iter().all(u8::is_ascii_hexdigit) {
                    return Err(PairingError::BadEncoding);
                }
                let hex = std::str::from_utf8(hex).map_err(|_| PairingError::BadEncoding)?;
                out.push(u8::from_str_radix(hex, 16).map_err(|_| PairingError::BadEncoding)?);
                i += 3;
            }
            b'+' => {
                out.push(b' ');
                i += 1;
            }
            b => {
                out.push(b);
                i += 1;
            }
        }
    }
    String::from_utf8(out).map_err(|_| PairingError::BadEncoding)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample() -> PairingLink {
        PairingLink::new("Moto E7 Plus", Some("e7.tail1234.ts.net"), Some("100.101.102.103"), 8440, "s3cr3t-Tok_en~1")
            .unwrap()
    }

    #[test]
    fn roundtrips_through_uri() {
        let link = sample();
        let uri = link.to_uri();
        assert_eq!(
            uri,
            "meshfiles://pair?v=1&alias=Moto%20E7%20Plus&host=e7.tail1234.ts.net&ip=100.101.102.103&port=8440&token=s3cr3t-Tok_en~1"
        );
        assert_eq!(PairingLink::parse(&uri).unwrap(), link);
    }

    #[test]
    fn roundtrips_unicode_and_reserved_characters() {
        let link = PairingLink::new("Teléfono de José & Co=1", None, Some("100.64.0.9"), 9, "a&b=c/d?e#f%g").unwrap();
        let uri = link.to_uri();
        assert!(!uri.contains(' ') && uri.matches('&').count() == 4);
        assert_eq!(PairingLink::parse(&uri).unwrap(), link);
    }

    #[test]
    fn accepts_plus_as_space_from_java_urlencoder() {
        let l = PairingLink::parse("meshfiles://pair?v=1&alias=My+Phone&ip=100.64.0.1&port=8440&token=t").unwrap();
        assert_eq!(l.alias, "My Phone");
    }

    #[test]
    fn host_first_then_ip_fallback_order() {
        assert_eq!(
            sample().base_urls(),
            ["http://e7.tail1234.ts.net:8440", "http://100.101.102.103:8440"]
        );
        let ip_only = PairingLink::parse("meshfiles://pair?v=1&ip=100.64.0.1&port=1&token=t").unwrap();
        assert_eq!(ip_only.base_urls(), ["http://100.64.0.1:1"]);
        let v6 = PairingLink::new("x", None, Some("fd7a:115c:a1e0::1"), 8440, "t").unwrap();
        assert_eq!(v6.base_urls(), ["http://[fd7a:115c:a1e0::1]:8440"]);
        let v6_host = PairingLink::new("x", Some("fd7a:115c:a1e0::2"), None, 8440, "t").unwrap();
        assert_eq!(v6_host.base_urls(), ["http://[fd7a:115c:a1e0::2]:8440"]);
    }

    #[test]
    fn alias_falls_back_to_host_then_ip() {
        let a = PairingLink::parse("meshfiles://pair?v=1&host=Pixel.ts.net&ip=100.64.0.1&port=8440&token=t").unwrap();
        assert_eq!(a.alias, "pixel.ts.net");
        let b = PairingLink::parse("meshfiles://pair?v=1&ip=100.64.0.1&port=8440&token=t").unwrap();
        assert_eq!(b.alias, "100.64.0.1");
    }

    #[test]
    fn scheme_and_target_are_strict() {
        for bad in ["http://pair?v=1&ip=100.64.0.1&port=1&token=t", "meshfile://pair?v=1", "pair?v=1", ""] {
            assert_eq!(PairingLink::parse(bad), Err(PairingError::WrongScheme), "{bad}");
        }
        assert_eq!(
            PairingLink::parse("meshfiles://evil?v=1&ip=100.64.0.1&port=1&token=t"),
            Err(PairingError::WrongTarget)
        );
        assert_eq!(PairingLink::parse("meshfiles://pair"), Err(PairingError::MissingQuery));
        assert_eq!(PairingLink::parse("meshfiles://pair?"), Err(PairingError::MissingQuery));
    }

    #[test]
    fn port_range_is_enforced() {
        for p in ["0", "65536", "-1", "80x", "", "99999999999"] {
            let uri = format!("meshfiles://pair?v=1&ip=100.64.0.1&port={p}&token=t");
            assert!(matches!(PairingLink::parse(&uri), Err(PairingError::InvalidPort(_))), "port {p:?}");
        }
        assert!(PairingLink::parse("meshfiles://pair?v=1&ip=100.64.0.1&port=65535&token=t").is_ok());
        assert!(PairingLink::parse("meshfiles://pair?v=1&ip=100.64.0.1&port=1&token=t").is_ok());
    }

    #[test]
    fn token_must_be_present_and_non_empty() {
        assert_eq!(
            PairingLink::parse("meshfiles://pair?v=1&ip=100.64.0.1&port=1"),
            Err(PairingError::MissingParam("token"))
        );
        for t in ["", "%20%20"] {
            let uri = format!("meshfiles://pair?v=1&ip=100.64.0.1&port=1&token={t}");
            assert_eq!(PairingLink::parse(&uri), Err(PairingError::EmptyToken), "token {t:?}");
        }
        assert_eq!(
            PairingLink::parse("meshfiles://pair?v=1&ip=100.64.0.1&port=1&token=a%20b"),
            Err(PairingError::InvalidToken)
        );
        assert_eq!(
            PairingLink::parse("meshfiles://pair?v=1&ip=100.64.0.1&port=1&token=a%00b"),
            Err(PairingError::InvalidToken)
        );
    }

    #[test]
    fn host_and_ip_formats_are_validated() {
        for h in ["-bad.ts.net", "a..b", "under_score.ts.net", "sp ace", "exa%2Fmple.com", "a".repeat(64).as_str()] {
            let uri = format!("meshfiles://pair?v=1&host={}&port=1&token=t", percent_encode(h));
            assert!(matches!(PairingLink::parse(&uri), Err(PairingError::InvalidHost(_))), "host {h:?}");
        }
        for i in ["100.64.0.256", "100.64.0", "not-an-ip", "100.64.0.1/24"] {
            let uri = format!("meshfiles://pair?v=1&ip={}&port=1&token=t", percent_encode(i));
            assert!(matches!(PairingLink::parse(&uri), Err(PairingError::InvalidIp(_))), "ip {i:?}");
        }
        assert_eq!(
            PairingLink::parse("meshfiles://pair?v=1&port=1&token=t"),
            Err(PairingError::NoAddress)
        );
    }

    #[test]
    fn rejects_bad_versions_duplicates_and_encodings() {
        assert_eq!(
            PairingLink::parse("meshfiles://pair?v=2&ip=100.64.0.1&port=1&token=t"),
            Err(PairingError::UnsupportedVersion("2".into()))
        );
        assert_eq!(
            PairingLink::parse("meshfiles://pair?ip=100.64.0.1&port=1&token=t"),
            Err(PairingError::MissingParam("v"))
        );
        assert_eq!(
            PairingLink::parse("meshfiles://pair?v=1&ip=100.64.0.1&port=1&token=a&token=b"),
            Err(PairingError::DuplicateParam("token".into()))
        );
        for bad in ["%", "%4", "%zz", "%+5", "%FF%FE"] {
            let uri = format!("meshfiles://pair?v=1&alias={bad}&ip=100.64.0.1&port=1&token=t");
            assert_eq!(PairingLink::parse(&uri), Err(PairingError::BadEncoding), "{bad}");
        }
        let long = format!("meshfiles://pair?v=1&ip=100.64.0.1&port=1&token={}", "a".repeat(3000));
        assert_eq!(PairingLink::parse(&long), Err(PairingError::TooLong));
    }

    #[test]
    fn alias_rules_and_unknown_keys() {
        let ctrl = "meshfiles://pair?v=1&alias=a%0Ab&ip=100.64.0.1&port=1&token=t";
        assert_eq!(PairingLink::parse(ctrl), Err(PairingError::InvalidAlias));
        let long = format!("meshfiles://pair?v=1&alias={}&ip=100.64.0.1&port=1&token=t", "a".repeat(65));
        assert_eq!(PairingLink::parse(&long), Err(PairingError::InvalidAlias));
        // Unknown keys and fragments are ignored; scheme/target are case-insensitive.
        let ok = PairingLink::parse("MeshFiles://PAIR/?v=1&future=1&alias=x&ip=100.64.0.1&port=7&token=t#frag").unwrap();
        assert_eq!((ok.alias.as_str(), ok.port), ("x", 7));
    }
}
