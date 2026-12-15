//! Web clip (SSRF-guarded), DuckDuckGo scrape, readable-HTML extraction.
use crate::util::*;
use serde_json::Value;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, ToSocketAddrs};
use std::time::Duration;

pub fn is_global_v4(a: Ipv4Addr) -> bool {
    let o = a.octets();
    let n = u32::from(a);
    let in_net = |net: [u8; 4], bits: u32| { let nn = u32::from(Ipv4Addr::from(net)); (n >> (32 - bits)) == (nn >> (32 - bits)) };
    !(in_net([0, 0, 0, 0], 8) || in_net([10, 0, 0, 0], 8) || in_net([100, 64, 0, 0], 10) || in_net([127, 0, 0, 0], 8) || in_net([169, 254, 0, 0], 16)
        || in_net([172, 16, 0, 0], 12) || (in_net([192, 0, 0, 0], 24) && !(o == [192, 0, 0, 9] || o == [192, 0, 0, 10])) || in_net([192, 0, 2, 0], 24)
        || in_net([192, 88, 99, 0], 24) || in_net([192, 168, 0, 0], 16) || in_net([198, 18, 0, 0], 15) || in_net([198, 51, 100, 0], 24)
        || in_net([203, 0, 113, 0], 24) || in_net([240, 0, 0, 0], 4) || n == u32::MAX)
}
pub fn is_global_v6(a: Ipv6Addr) -> bool {
    if let Some(v4) = a.to_ipv4_mapped() { return is_global_v4(v4); }
    let s = a.segments();
    !(a.is_loopback() || a.is_unspecified() || (s[0] & 0xfe00) == 0xfc00 || (s[0] & 0xffc0) == 0xfe80 || (s[0] == 0x2001 && s[1] == 0x0db8)
        || (s[0] == 0x64 && s[1] == 0xff9b && s[2] == 1) || (s[0] == 0x100 && s[1..4] == [0, 0, 0]))
}
pub fn is_global(ip: IpAddr) -> bool { match ip { IpAddr::V4(a) => is_global_v4(a), IpAddr::V6(a) => is_global_v6(a) } }

struct Url { scheme: String, host: String, port: Option<u16>, rest: String }
fn parse_url(u: &str) -> Option<Url> {
    let (scheme, rest) = u.split_once("://")?;
    let end = rest.find(|c| c == '/' || c == '?' || c == '#').unwrap_or(rest.len());
    let auth = &rest[..end];
    let auth = auth.rsplit('@').next().unwrap_or(auth);
    let (host, port) = if let Some(h) = auth.strip_prefix('[') {
        let (h, r) = h.split_once(']')?;
        (h.to_string(), r.strip_prefix(':').and_then(|p| p.parse().ok()))
    } else if let Some((h, p)) = auth.rsplit_once(':') { (h.to_string(), p.parse().ok()) } else { (auth.to_string(), None) };
    Some(Url { scheme: scheme.to_lowercase(), host: host.to_lowercase(), port, rest: rest[end..].to_string() })
}

/// Err(ValueError) unless url is http(s) and every address its host resolves to is public
pub fn public_url(url: &str) -> R<()> {
    let u = match parse_url(url) { Some(u) if (u.scheme == "http" || u.scheme == "https") && !u.host.is_empty() => u, _ => return verr("only http/https links can be clipped") };
    let addrs: Vec<_> = match (u.host.as_str(), u.port.unwrap_or(443)).to_socket_addrs() { Ok(a) => a.collect(), Err(_) => return verr("can't resolve that host") };
    if addrs.is_empty() || addrs.iter().any(|a| !is_global(a.ip())) { return verr("that address is private — refusing"); }
    Ok(())
}

fn urljoin(base: &str, loc: &str) -> String {
    if loc.contains("://") { return loc.to_string(); }
    let Some(u) = parse_url(base) else { return loc.to_string() };
    let origin = format!("{}://{}{}", u.scheme, u.host, u.port.map(|p| format!(":{}", p)).unwrap_or_default());
    if let Some(r) = loc.strip_prefix("//") { return format!("{}://{}", u.scheme, r); }
    if loc.starts_with('/') { return format!("{}{}", origin, loc); }
    let path = u.rest.split(|c| c == '?' || c == '#').next().unwrap_or("");
    let dir = match path.rfind('/') { Some(i) => &path[..=i], None => "/" };
    format!("{}{}{}", origin, dir, loc)
}

// ---------------------------------------------------------------- readable html
fn decode_entities(s: &str) -> String {
    if !s.contains('&') { return s.to_string(); }
    let named: &[(&str, &str)] = &[("amp", "&"), ("lt", "<"), ("gt", ">"), ("quot", "\""), ("apos", "'"), ("nbsp", "\u{a0}"), ("copy", "©"), ("reg", "®"),
        ("hellip", "…"), ("mdash", "—"), ("ndash", "–"), ("lsquo", "‘"), ("rsquo", "’"), ("ldquo", "“"), ("rdquo", "”"), ("laquo", "«"), ("raquo", "»"),
        ("middot", "·"), ("bull", "•"), ("times", "×"), ("divide", "÷"), ("deg", "°"), ("plusmn", "±"), ("trade", "™"), ("euro", "€"), ("pound", "£"),
        ("yen", "¥"), ("cent", "¢"), ("sect", "§"), ("para", "¶"), ("larr", "←"), ("rarr", "→"), ("uarr", "↑"), ("darr", "↓"), ("eacute", "é"), ("egrave", "è"),
        ("agrave", "à"), ("aacute", "á"), ("uuml", "ü"), ("ouml", "ö"), ("auml", "ä"), ("ntilde", "ñ"), ("ccedil", "ç"), ("szlig", "ß"), ("shy", "\u{ad}"),
        ("thinsp", "\u{2009}"), ("ensp", "\u{2002}"), ("emsp", "\u{2003}"), ("zwnj", "\u{200c}"), ("zwj", "\u{200d}")];
    let chars: Vec<char> = s.chars().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < chars.len() {
        if chars[i] != '&' { out.push(chars[i]); i += 1; continue; }
        let mut j = i + 1;
        while j < chars.len() && j - i < 12 && (chars[j].is_ascii_alphanumeric() || chars[j] == '#') { j += 1; }
        let body: String = chars[i + 1..j].iter().collect();
        let semi = j < chars.len() && chars[j] == ';';
        let rep = if let Some(h) = body.strip_prefix('#') {
            let cp = if let Some(x) = h.strip_prefix(|c| c == 'x' || c == 'X') { u32::from_str_radix(x, 16).ok() } else { h.parse().ok() };
            cp.and_then(char::from_u32).map(|c| c.to_string())
        } else if semi || matches!(body.as_str(), "amp" | "lt" | "gt" | "quot" | "nbsp" | "copy" | "reg") {
            named.iter().find(|(n, _)| *n == body).map(|(_, v)| v.to_string())
        } else { None };
        match rep {
            Some(r) => { out.push_str(&r); i = if semi { j + 1 } else { j }; }
            None => { out.push('&'); i += 1; }
        }
    }
    out
}

pub struct Readable { title: String, all: String, main: String, skip: i32, in_title: bool, in_main: i32 }
const SKIP: [&str; 12] = ["script", "style", "nav", "header", "footer", "aside", "form", "noscript", "svg", "template", "iframe", "x-none"];
const BLOCK: [&str; 17] = ["p", "div", "br", "li", "h1", "h2", "h3", "h4", "h5", "h6", "tr", "section", "article", "blockquote", "pre", "x1", "x2"];
impl Readable {
    pub fn new() -> Readable { Readable { title: String::new(), all: String::new(), main: String::new(), skip: 0, in_title: false, in_main: 0 } }
    fn add(&mut self, s: &str) { self.all.push_str(s); if self.in_main > 0 { self.main.push_str(s); } }
    fn start(&mut self, t: &str) {
        if SKIP.contains(&t) { self.skip += 1; } else if t == "title" { self.in_title = true; } else if t == "article" || t == "main" { self.in_main += 1; }
        if BLOCK.contains(&t) { self.add("\n"); }
    }
    fn end(&mut self, t: &str) {
        if SKIP.contains(&t) && self.skip > 0 { self.skip -= 1; } else if t == "title" { self.in_title = false; } else if (t == "article" || t == "main") && self.in_main > 0 { self.in_main -= 1; }
        if BLOCK.contains(&t) { self.add("\n"); }
    }
    fn data(&mut self, d: &str) {
        let d = decode_entities(d);
        if self.in_title { self.title.push_str(&d); } else if self.skip == 0 { self.add(&d); }
    }
    pub fn feed(&mut self, html: &str) {
        let b: Vec<char> = html.chars().collect();
        let n = b.len();
        let mut i = 0;
        let mut buf = String::new();
        let lower = |c: &[char]| c.iter().collect::<String>().to_lowercase();
        while i < n {
            if b[i] != '<' { buf.push(b[i]); i += 1; continue; }
            let nx = b.get(i + 1).copied();
            if nx == Some('!') || nx == Some('?') {
                if b[i..].starts_with(&['<', '!', '-', '-']) {
                    let rest: String = b[i + 4..].iter().collect();
                    match rest.find("-->") { Some(p) => { i += 4 + rest[..p].chars().count() + 3; } None => { i = n; } }
                } else { while i < n && b[i] != '>' { i += 1; } i += 1; }
                continue;
            }
            let closing = nx == Some('/');
            let ns = if closing { i + 2 } else { i + 1 };
            if !b.get(ns).map(|c| c.is_ascii_alphabetic()).unwrap_or(false) { buf.push('<'); i += 1; continue; }
            // find tag end honouring quotes
            let mut j = ns;
            let mut q: Option<char> = None;
            while j < n {
                match (q, b[j]) {
                    (None, '>') => break,
                    (None, c @ ('"' | '\'')) => q = Some(c),
                    (Some(qc), c) if c == qc => q = None,
                    _ => {}
                }
                j += 1;
            }
            if j >= n { buf.extend(&b[i..]); break; }
            if !buf.is_empty() { let d = std::mem::take(&mut buf); self.data(&d); }
            let inner = &b[ns..j];
            let nm_end = inner.iter().position(|c| c.is_whitespace() || *c == '/').unwrap_or(inner.len());
            let name = lower(&inner[..nm_end]);
            let selfclose = !closing && inner.last() == Some(&'/');
            i = j + 1;
            if closing { self.end(&name); continue; }
            self.start(&name);
            if selfclose { self.end(&name); continue; }
            if name == "script" || name == "style" {
                let rest: String = b[i..].iter().collect();
                let close = format!("</{}", name);
                let lr = rest.to_lowercase();
                match lr.find(&close) {
                    Some(p) => { let txt: String = rest.chars().take(rest[..p].chars().count()).collect(); self.data(&txt); i += rest[..p].chars().count(); }
                    None => { self.data(&rest); i = n; }
                }
            }
        }
        if !buf.is_empty() { let d = std::mem::take(&mut buf); self.data(&d); }
    }
    pub fn result(&self) -> (String, String) {
        let ws = regex::Regex::new(r"[ \t\r\x0c\x0b]+").unwrap();
        let nn = regex::Regex::new(r"\n\s*\n+").unwrap();
        let clean = |s: &str| nn.replace_all(&ws.replace_all(s, " "), "\n\n").trim().to_string();
        let main = clean(&self.main);
        let title = regex::Regex::new(r"\s+").unwrap().replace_all(&self.title, " ").trim().to_string();
        (title, if main.chars().count() > 500 { main } else { clean(&self.all) })
    }
}

pub fn clip_page(url: &str) -> R<Value> {
    let mut url = url.to_string();
    let agent = ureq::AgentBuilder::new().redirects(0).build();
    for _ in 0..5 {
        public_url(&url)?;
        let r = agent.get(&url).timeout(Duration::from_secs(10)).set("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) InkClipper").call();
        let resp = match r {
            Ok(r) => r,
            Err(ureq::Error::Status(code, r)) => {
                if code != 200 { /* handled below */ }
                r
            }
            Err(ureq::Error::Transport(t)) => return verr(t.to_string()),
        };
        let code = resp.status();
        if [301, 302, 303, 307, 308].contains(&code) {
            if let Some(loc) = resp.header("Location") { url = urljoin(&url, loc); continue; }
        }
        if code >= 300 { return verr(format!("page returned HTTP {}", code)); }
        let ctype = resp.header("Content-Type").unwrap_or("").to_string();
        if !ctype.is_empty() && !regex::Regex::new(r"(?i)html|text/plain").unwrap().is_match(&ctype) {
            return verr(format!("not a web page ({})", ctype.split(';').next().unwrap()));
        }
        let mut raw = vec![];
        std::io::Read::read_to_end(&mut std::io::Read::take(resp.into_reader(), 3_000_001), &mut raw).map_err(|e| Err::V(e.to_string()))?;
        if raw.len() > 3_000_000 { return verr("page is over 3 MB"); }
        let cs = regex::Regex::new(r"(?i)charset=([\w-]+)").unwrap().captures(&ctype).map(|c| c[1].to_lowercase()).unwrap_or_else(|| "utf-8".into());
        let html = if cs == "latin-1" || cs == "iso-8859-1" || cs == "windows-1252" || cs == "latin1" { raw.iter().map(|b| *b as char).collect::<String>() } else { String::from_utf8_lossy(&raw).into_owned() };
        let mut p = Readable::new();
        p.feed(&html);
        let (title, text) = p.result();
        if text.is_empty() { return verr("no readable text on that page"); }
        let host = parse_url(&url).map(|u| u.host).unwrap_or_default();
        return Ok(crate::pyjson::obj(vec![("title", if title.is_empty() { host } else { title }.into()), ("text", text.chars().take(100_000).collect::<String>().into()), ("url", url.into())]));
    }
    verr("too many redirects")
}

pub fn ddg_search(q: &str) -> R<Vec<Value>> {
    if q.trim().is_empty() { return Ok(vec![]); }
    let qq: String = q.chars().take(300).collect();
    let resp = ureq::get(&format!("https://html.duckduckgo.com/html/?q={}", quote(&qq))).timeout(Duration::from_secs(10)).set("User-Agent", "Mozilla/5.0 (X11; Linux x86_64)").call().map_err(|e| Err::X(e.to_string()))?;
    let mut raw = vec![];
    std::io::Read::read_to_end(&mut std::io::Read::take(resp.into_reader(), 1_000_000), &mut raw)?;
    let page = String::from_utf8_lossy(&raw).into_owned();
    let strip = |h: &str| decode_entities(regex::Regex::new(r"<[^>]+>").unwrap().replace_all(h, "").as_ref()).trim().to_string();
    let rx = regex::Regex::new(r#"(?s)class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>.*?class="result__snippet"[^>]*>(.*?)</a>"#).unwrap();
    let mut out = vec![];
    for m in rx.captures_iter(&page) {
        let mut u = decode_entities(&m[1]);
        if u.contains("uddg=") {
            let qs = u.split_once('?').map(|x| x.1).unwrap_or("");
            if let Some((_, v)) = parse_qs(qs).into_iter().find(|(k, _)| k == "uddg") { u = v; }
        }
        if u.starts_with("//") { u = format!("https:{}", u); }
        out.push(crate::pyjson::obj(vec![("title", strip(&m[2]).into()), ("url", u.into()), ("snippet", strip(&m[3]).into())]));
        if out.len() == 5 { break; }
    }
    Ok(out)
}
