//! HTTP/1.0-style threaded server (like http.server) + every route of server.py.
use crate::auth::*;
use crate::cfg::*;
use crate::ocr::*;
use crate::pyjson::*;
use crate::store::*;
use crate::util::*;
use crate::{bad, ext, podcast, search};
use serde_json::{Map, Value};
use std::collections::HashMap;
use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::PathBuf;

pub struct Req {
    #[allow(dead_code)]
    pub method: String,
    pub path: String,
    pub query: Vec<(String, String)>,
    pub headers: Vec<(String, String)>,
    pub peer: String,
    rd: BufReader<TcpStream>,
}
/// Is this caller another machine? X-Forwarded-For is only believed from a proxy on this machine;
/// a direct caller cannot claim to be local with it.
pub fn is_remote(peer: &str, xff: Option<&str>, own: &std::collections::HashSet<String>) -> bool {
    if !own.contains(peer) { return true; }
    // last entry = the address the local proxy itself saw; earlier entries are whatever the caller sent
    let ip = xff.filter(|s| !s.is_empty()).unwrap_or(peer).rsplit(',').next().unwrap_or("").trim();
    !own.contains(ip)
}

impl Req {
    pub fn h(&self, k: &str) -> Option<&str> { let k = k.to_lowercase(); self.headers.iter().find(|(a, _)| *a == k).map(|(_, v)| v.as_str()) }
    pub fn q(&self, k: &str) -> String { self.query.iter().find(|(a, _)| a == k).map(|(_, v)| v.clone()).unwrap_or_default() }
    pub fn qmap(&self) -> HashMap<String, String> { self.query.iter().cloned().collect() }
    fn clen(&self) -> R<usize> {
        match self.h("content-length") {
            None => Ok(0),
            Some(s) if s.trim().is_empty() => Ok(0),
            Some(s) => s.trim().parse::<usize>().map_err(|_| Err::V(format!("invalid literal for int() with base 10: {}", py_repr(s)))),
        }
    }
    fn read_n(&mut self, n: usize) -> R<Vec<u8>> {
        let mut b = vec![0u8; n];
        let mut got = 0;
        while got < n {
            match self.rd.read(&mut b[got..]) { Ok(0) => break, Ok(k) => got += k, Err(e) => return Err(e.into()) }
        }
        b.truncate(got);
        Ok(b)
    }
    fn body(&mut self) -> R<Value> {
        let n = self.clen()?;
        if n > 20_000_000 { bad!("too large"); }
        let raw = self.read_n(n)?;
        let v: Value = if raw.is_empty() { Value::Object(Map::new()) } else { serde_json::from_slice(&raw)? };
        Ok(v)
    }
    pub fn remote(&self) -> bool { is_remote(&self.peer, self.h("x-forwarded-for"), &own_ips()) }
    pub fn authed(&self) -> bool {
        if !self.path.starts_with("/api/") || PUBLIC.contains(&self.path.as_str()) || !self.remote() { return true; }
        key_valid(&bearer(self.h("authorization")))
    }
    fn device_name(&self) -> String { device_name(self.h("authorization")) }
}

pub enum Resp {
    Json(u16, Value),
    Bytes(u16, Vec<u8>, String),
    File(PathBuf, String),
    Empty(u16, Vec<(String, String)>),
    /// Close-delimited streamed body (HTTP/1.0: no Content-Length, no chunking). The closure writes; each `sse` call flushes.
    Stream(Box<dyn FnOnce(&mut dyn Write) -> std::io::Result<()> + Send>),
}

/// Server-sent-events framing: one `data: <json>` line + blank line, flushed immediately.
pub fn sse(w: &mut dyn Write, v: &Value) -> std::io::Result<()> {
    let mut b = Vec::with_capacity(64);
    b.extend_from_slice(b"data: ");
    b.extend_from_slice(serde_json::to_string(v).unwrap_or_else(|_| "{}".into()).as_bytes());
    b.extend_from_slice(b"\n\n");
    w.write_all(&b)?;
    w.flush()
}
pub fn stream_head() -> Vec<u8> {
    format!("HTTP/1.0 200 OK\r\nServer: ink-server\r\nDate: {}\r\nContent-Type: text/event-stream; charset=utf-8\r\nCache-Control: no-cache\r\nX-Accel-Buffering: no\r\n\r\n", chrono::Utc::now().format("%a, %d %b %Y %H:%M:%S GMT")).into_bytes()
}
fn ok(v: Value) -> R<Resp> { Ok(Resp::Json(200, v)) }
fn okj(items: Vec<(&str, Value)>) -> R<Resp> { Ok(Resp::Json(200, obj(items))) }
fn status_text(c: u16) -> &'static str {
    match c { 200 => "OK", 206 => "Partial Content", 400 => "Bad Request", 401 => "Unauthorized", 403 => "Forbidden", 404 => "Not Found", 409 => "Conflict", 416 => "Range Not Satisfiable", 500 => "Internal Server Error", 501 => "Not Implemented", _ => "OK" }
}

fn head(code: u16, ctype: Option<&str>, extra: &[(String, String)], len: u64) -> Vec<u8> {
    let mut s = format!("HTTP/1.0 {} {}\r\nServer: ink-server\r\nDate: {}\r\n", code, status_text(code), chrono::Utc::now().format("%a, %d %b %Y %H:%M:%S GMT"));
    if let Some(c) = ctype { s.push_str(&format!("Content-Type: {}\r\n", c)); }
    for (k, v) in extra { s.push_str(&format!("{}: {}\r\n", k, v)); }
    s.push_str(&format!("Content-Length: {}\r\n\r\n", len));
    s.into_bytes()
}

fn write_resp(w: &mut TcpStream, r: Resp, range: Option<&str>) -> std::io::Result<()> {
    let nc = vec![("Cache-Control".to_string(), "no-cache".to_string())];
    match r {
        Resp::Json(code, v) => { let b = dumps(&v).into_bytes(); w.write_all(&head(code, Some("application/json"), &nc, b.len() as u64))?; w.write_all(&b) }
        Resp::Bytes(code, b, ct) => { w.write_all(&head(code, Some(&ct), &nc, b.len() as u64))?; w.write_all(&b) }
        Resp::Empty(code, hs) => w.write_all(&head(code, None, &hs, 0)),
        Resp::Stream(f) => {
            let _ = w.set_nodelay(true);
            w.write_all(&stream_head())?;
            w.flush()?;
            f(w)
        }
        Resp::File(path, ct) => {
            let size = fs::metadata(&path)?.len();
            let (mut a, mut b, mut code) = (0u64, size.wrapping_sub(1), 200u16);
            static RX: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
            let rx = RX.get_or_init(|| regex::Regex::new(r"^bytes=(\d*)-(\d*)$").unwrap());
            if let Some(m) = rx.captures(range.unwrap_or("")) {
                if !m[1].is_empty() || !m[2].is_empty() {
                    if !m[1].is_empty() {
                        a = m[1].parse().unwrap_or(u64::MAX);
                        b = if !m[2].is_empty() { m[2].parse::<u64>().unwrap_or(u64::MAX).min(size.saturating_sub(1)) } else { size.saturating_sub(1) };
                    } else { a = size.saturating_sub(m[2].parse().unwrap_or(u64::MAX)); }
                    if a >= size || a > b {
                        return w.write_all(&head(416, None, &[("Content-Range".into(), format!("bytes */{}", size))], 0));
                    }
                    code = 206;
                }
            }
            let len = if size == 0 { 0 } else { b - a + 1 };
            let mut hs = vec![("Accept-Ranges".to_string(), "bytes".to_string()), ("Cache-Control".to_string(), "no-cache".to_string())];
            if code == 206 { hs.push(("Content-Range".into(), format!("bytes {}-{}/{}", a, b, size))); }
            w.write_all(&head(code, Some(&ct), &hs, len))?;
            let mut f = fs::File::open(&path)?;
            std::io::Seek::seek(&mut f, std::io::SeekFrom::Start(a))?;
            std::io::copy(&mut Read::take(f, len), w)?;
            Ok(())
        }
    }
}

fn json_err(e: Err) -> Resp {
    match e { Err::V(m) => Resp::Json(400, obj(vec![("error", m.into())])), Err::X(m) => Resp::Json(500, obj(vec![("error", m.into())])) }
}

pub fn serve(listener: TcpListener) {
    for conn in listener.incoming() {
        let Ok(stream) = conn else { continue };
        std::thread::spawn(move || { let _ = handle(stream); });
    }
}

fn handle(stream: TcpStream) -> std::io::Result<()> {
    stream.set_read_timeout(Some(std::time::Duration::from_secs(300)))?;
    stream.set_write_timeout(Some(std::time::Duration::from_secs(300)))?;
    let peer = stream.peer_addr().map(|a| a.ip().to_string()).unwrap_or_default();
    let mut w = stream.try_clone()?;
    let mut rd = BufReader::with_capacity(64 * 1024, stream);
    let mut line = String::new();
    if rd.read_line(&mut line)? == 0 { return Ok(()); }
    let mut parts = line.split_whitespace();
    let (method, target) = (parts.next().unwrap_or("").to_string(), parts.next().unwrap_or("").to_string());
    if method.is_empty() || target.is_empty() { return w.write_all(&head(400, Some("application/json"), &[], 0)); }
    let mut headers = vec![];
    loop {
        let mut l = String::new();
        if rd.read_line(&mut l)? == 0 { break; }
        let l = l.trim_end_matches(&['\r', '\n'][..]).to_string();
        if l.is_empty() { break; }
        if headers.len() > 100 { return w.write_all(&head(431, None, &[], 0)); }
        if let Some((k, v)) = l.split_once(':') { headers.push((k.trim().to_lowercase(), v.trim().to_string())); }
    }
    let (pq, _) = target.split_once('#').unwrap_or((&target, ""));
    let (path, qs) = pq.split_once('?').unwrap_or((pq, ""));
    let mut req = Req { method: method.clone(), path: path.to_string(), query: parse_qs(qs), headers, peer, rd };
    if req.h("expect").map(|e| e.eq_ignore_ascii_case("100-continue")).unwrap_or(false) { w.write_all(b"HTTP/1.1 100 Continue\r\n\r\n")?; }
    let range = req.h("range").map(String::from);
    let out = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| match method.as_str() {
        "HEAD" => do_head(&req),
        "GET" => do_get(&mut req),
        "PUT" => do_put(&mut req),
        "POST" => do_post(&mut req),
        _ => Resp::Bytes(501, format!("Unsupported method ({})", py_repr(&method)).into_bytes(), "text/plain".into()),
    }));
    let resp = out.unwrap_or_else(|_| Resp::Json(500, obj(vec![("error", "internal error".into())])));
    let r = write_resp(&mut w, resp, range.as_deref());
    let _ = w.flush();
    let _ = w.shutdown(std::net::Shutdown::Write);
    r
}

fn unauth() -> Resp { Resp::Json(401, obj(vec![("error", "pair this device first".into())])) }

fn do_head(req: &Req) -> Resp {
    if !req.authed() { return Resp::Empty(401, vec![]); }
    if req.path == "/api/upload/status" {
        return match upload_received(&req.q("id")) {
            Ok(n) => Resp::Empty(200, vec![("X-Received".into(), n.to_string())]),
            Err(e) => json_err(e),
        };
    }
    Resp::Empty(404, vec![])
}

fn static_type(p: &str) -> Option<&'static str> {
    match p { "/manifest.webmanifest" => Some("application/manifest+json"), "/sw.js" => Some("text/javascript"), "/icon-192.png" | "/icon-512.png" => Some("image/png"), _ => None }
}
fn nf() -> Resp { Resp::Json(404, obj(vec![("error", "not found".into())])) }
fn np(req: &Req) -> R<PathBuf> { note_path(&req.q("f"), &req.q("n")) }
fn nobody(code: u16, msg: &str) -> R<Resp> { Ok(Resp::Json(code, obj(vec![("error", msg.into())]))) }

fn do_get(req: &mut Req) -> Resp {
    if !req.authed() { return unauth(); }
    match get_route(req) { Ok(r) => r, Err(e) => json_err(e) }
}

fn get_route(req: &mut Req) -> R<Resp> {
    let c = cfg();
    let path = req.path.clone();
    if path == "/" || path == "/index.html" { return Ok(Resp::Bytes(200, fs::read(c.here.join("index.html"))?, "text/html; charset=utf-8".into())); }
    if let Some(ct) = static_type(&path) { return Ok(Resp::Bytes(200, fs::read(c.here.join(&path[1..]))?, ct.into())); }
    if path == "/ink.apk" && c.apk.exists() { return Ok(Resp::File(c.apk.clone(), "application/vnd.android.package-archive".into())); }
    if path.starts_with("/api/agent/") { return crate::agentctl::get(req); }
    match path.as_str() {
        "/api/podcast" => ok(podcast::status(&np(req)?, false, &sg(&req.q("length"), "auto"), &sg(&req.q("voice"), "female"), false)?),
        "/api/podcast/voices" => okj(vec![("voices", Value::Array(podcast::voices().into_iter().map(Value::from).collect()))]),
        "/api/podcast/audio" => {
            let m4a = with_name(&np(req)?, &format!("{}.podcast.m4a", safe(&req.q("n"))?));
            if m4a.exists() { Ok(Resp::File(m4a, "audio/mp4".into())) } else { nobody(404, "no audio") }
        }
        "/api/pdf" => { let pdf = with_suffix(&np(req)?, ".pdf"); if pdf.exists() { Ok(Resp::File(pdf, "application/pdf".into())) } else { nobody(404, "no pdf") } }
        "/api/outline" => ok(ext::pdf_outline(&with_suffix(&np(req)?, ".pdf"))),
        "/api/presence" => Ok(Resp::Bytes(200, fs::read(&c.presence).unwrap_or_else(|_| b"{}".to_vec()), "application/json".into())),
        "/api/asset" => {
            let f = with_suffix(&np(req)?, ".assets").join(safe(&req.q("file"))?);
            if f.exists() { Ok(Resp::File(f, "application/octet-stream".into())) } else { nobody(404, "no asset") }
        }
        "/api/upload/status" => okj(vec![("received", upload_received(&req.q("id"))?.into())]),
        "/api/versions" => {
            let d = with_suffix(&np(req)?, ".versions");
            let mut files = glob_children(&d, ".json");
            files.reverse();
            let mut out = vec![];
            for f in files {
                if let Ok(doc) = read_json(&f) {
                    out.push(obj(vec![("id", stem(&f).into()), ("strokes", doc.get("strokes").and_then(|s| s.as_array()).map(|a| a.len()).unwrap_or(0).into()), ("pages", doc.get("pages").cloned().unwrap_or(1.into()))]));
                }
            }
            ok(Value::Array(out))
        }
        "/api/version" => {
            let meta = c.apk.parent().unwrap().join("output-metadata.json");
            let el = if meta.exists() { read_json(&meta)?.get("elements").and_then(|e| e.get(0)).cloned().unwrap_or(Value::Null) } else { Value::Object(Map::new()) };
            okj(vec![("versionCode", el.get("versionCode").cloned().unwrap_or(0.into())), ("versionName", el.get("versionName").cloned().unwrap_or("".into())),
                ("size", fs::metadata(&c.apk).map(|m| m.len()).unwrap_or(0).into())])
        }
        "/api/ai/templates" => ok(Value::Array(AI_TEMPLATES.iter().map(|(k, d, s)| obj(vec![("name", (*k).into()), ("description", (*d).into()), ("sections", Value::Array(s.iter().map(|x| Value::from(*x)).collect()))])).collect())),
        "/api/ai" => ok(Value::Array(list_tabs(&np(req)?))),
        "/api/transcript" => { let md = with_suffix(&np(req)?, ".md"); Ok(Resp::Bytes(200, fs::read(&md).unwrap_or_default(), "text/markdown; charset=utf-8".into())) }
        "/api/command" => {
            let _g = lock();
            let cmds = if c.commands.exists() { read_json(&c.commands)? } else { Value::Array(vec![]) };
            let _ = fs::remove_file(&c.commands);
            ok(cmds)
        }
        "/api/trash" => ok(Value::Array(list_trash())),
        "/api/search" => get_search(req),
        "/api/timeline" => {
            let p = np(req)?;
            let doc = if p.exists() { read_json(&p)? } else { obj(vec![("strokes", Value::Array(vec![]))]) };
            let frm = opt_f(&req.q("from"))?;
            let to = opt_f(&req.q("to"))?;
            let mut t = timeline_data(&doc, frm, to);
            t.as_object_mut().unwrap().insert("ocr".into(), doc.get("ocr").cloned().unwrap_or(Value::Array(vec![])));
            ok(t)
        }
        "/api/replay" => {
            let p = np(req)?;
            if !p.exists() { return nobody(404, "no such note"); }
            let (f, t) = (req.q("from"), req.q("to"));
            if f.is_empty() || t.is_empty() { bad!("from and to required"); }
            let (f, t) = (pyfloat(&f)?, pyfloat(&t)?);
            Ok(Resp::Bytes(200, replay_png(&read_json(&p)?, f, t)?, "image/png".into()))
        }
        "/api/tree" => ok(Value::Array(tree())),
        "/api/todos" => ok(crate::todo::get()),
        "/api/note" => {
            let p = np(req)?;
            Ok(Resp::Bytes(200, if p.exists() { fs::read(&p)? } else { b"{\"strokes\":[],\"pages\":1}".to_vec() }, "application/json".into()))
        }
        "/api/devices/live" => match read_json(&c.devices_live) { Ok(v) => ok(v), Err(_) => ok(Value::Object(Map::new())) },
        _ => Ok(nf()),
    }
}
fn sg(s: &str, d: &str) -> String { if s.is_empty() { d.to_string() } else { s.to_string() } }
pub fn pyfloat(s: &str) -> R<f64> {
    s.trim().parse::<f64>().map_err(|_| Err::V(format!("could not convert string to float: {}", py_repr(s))))
}
fn opt_f(s: &str) -> R<Option<f64>> { if s.is_empty() { Ok(None) } else { Ok(Some(pyfloat(s)?)) } }

// ---------------------------------------------------------------- timeline / replay
fn stroke_page(st: &Value) -> i64 { st.get("pts").and_then(|p| p.get(0)).map(|p| (fnum(p.get(1), 0.0) / PAGE_H).floor() as i64).unwrap_or(0) }
fn vminmax(vals: &[&Value], max: bool) -> Value {
    let mut best: Option<&Value> = None;
    for v in vals { if best.map(|b| { let (x, y) = (v.as_f64().unwrap_or(0.0), b.as_f64().unwrap_or(0.0)); if max { x > y } else { x < y } }).unwrap_or(true) { best = Some(v); } }
    best.cloned().unwrap_or(0.into())
}
fn num_add(a: &Value, b: &Value) -> Value {
    match (a.as_i64(), b.as_i64()) { (Some(x), Some(y)) if a.is_i64() && b.is_i64() => Value::from(x + y), _ => Value::from(a.as_f64().unwrap_or(0.0) + b.as_f64().unwrap_or(0.0)) }
}
fn stroke_bbox(st: &Value) -> Value {
    let pts = st.get("pts").and_then(|p| p.as_array()).cloned().unwrap_or_default();
    if pts.is_empty() { return Value::Array(vec![0.into(), 0.into(), 0.into(), 0.into()]); }
    let z = Value::from(0);
    let xs: Vec<&Value> = pts.iter().map(|p| p.get(0).unwrap_or(&z)).collect();
    let ys: Vec<&Value> = pts.iter().map(|p| p.get(1).unwrap_or(&z)).collect();
    Value::Array(vec![vminmax(&xs, false), vminmax(&ys, false), vminmax(&xs, true), vminmax(&ys, true)])
}
pub fn timeline_data(doc: &Value, frm: Option<f64>, to: Option<f64>) -> Value {
    let mut rows: Vec<(Value, Value, Value, Value, Value)> = vec![]; // ts, dur, page, bbox, t
    for st in doc.get("strokes").and_then(|s| s.as_array()).map(|a| a.as_slice()).unwrap_or(&[]) {
        let Some(ts) = st.get("ts").filter(|t| !t.is_null()) else { continue };
        let tsf = ts.as_f64().unwrap_or(0.0);
        if frm.map(|f| tsf < f).unwrap_or(false) || to.map(|t| tsf > t).unwrap_or(false) { continue; }
        let dur = match st.get("dur") { Some(d) if truthy(d) => d.clone(), _ => 0.into() };
        rows.push((ts.clone(), dur, stroke_page(st).into(), stroke_bbox(st), st.get("t").cloned().unwrap_or("pen".into())));
    }
    rows.sort_by(|a, b| a.0.as_f64().partial_cmp(&b.0.as_f64()).unwrap_or(std::cmp::Ordering::Equal));
    let mut gaps = vec![];
    for w in rows.windows(2) {
        let end_a = num_add(&w[0].0, &w[0].1);
        let secs = (w[1].0.as_f64().unwrap_or(0.0) - end_a.as_f64().unwrap_or(0.0)) / 1000.0;
        if secs >= 60.0 { gaps.push(obj(vec![("start", end_a), ("end", w[1].0.clone()), ("seconds", ((secs * 10.0).round_ties_even() / 10.0).into())])); }
    }
    let active = rows.iter().fold(Value::from(0), |a, r| num_add(&a, &r.1));
    let summary = obj(vec![("first_ts", rows.first().map(|r| r.0.clone()).unwrap_or(Value::Null)), ("last_ts", rows.last().map(|r| r.0.clone()).unwrap_or(Value::Null)), ("active_ms", active), ("strokes", rows.len().into())]);
    let strokes: Vec<Value> = rows.into_iter().map(|r| obj(vec![("ts", r.0), ("dur", r.1), ("page", r.2), ("bbox", r.3), ("t", r.4)])).collect();
    obj(vec![("strokes", Value::Array(strokes)), ("gaps", Value::Array(gaps)), ("summary", summary)])
}

pub fn replay_png(doc: &Value, frm: f64, to: f64) -> R<Vec<u8>> {
    let strokes: Vec<Value> = doc.get("strokes").and_then(|s| s.as_array()).map(|a| a.iter().filter(|st| st.get("ts").and_then(|t| t.as_f64()).map(|t| frm <= t && t <= to).unwrap_or(false)).cloned().collect()).unwrap_or_default();
    let mut pages: Vec<i64> = strokes.iter().map(stroke_page).collect();
    pages.sort(); pages.dedup();
    if pages.is_empty() { pages.push(0); }
    let mut d2 = doc.clone();
    d2.as_object_mut().ok_or_else(|| Err::X("bad doc".into()))?.insert("strokes".into(), Value::Array(strokes));
    let pm = crate::render::render_pixmap(&d2, None, None)?;
    let s = crate::render::render_scale(as_i(doc.get("pages"), 1));
    let im = crate::render::to_rgb(&pm);
    drop(pm);
    let top = ((PAGE_H * pages[0] as f64 * s) as i64).clamp(0, im.height() as i64 - 1) as u32;
    let bot = ((PAGE_H * (pages[pages.len() - 1] + 1) as f64 * s) as i64).min(im.height() as i64).max(top as i64 + 1) as u32;
    let crop = image::imageops::crop_imm(&im, 0, top, im.width(), bot - top).to_image();
    let mut buf = vec![];
    image::DynamicImage::ImageRgb8(crop).write_to(&mut std::io::Cursor::new(&mut buf), image::ImageFormat::Png).map_err(|e| Err::X(e.to_string()))?;
    Ok(buf)
}

// ---------------------------------------------------------------- search
fn get_search(req: &Req) -> R<Resp> {
    let rx = req.q("regex") == "1";
    let q0 = req.q("q").trim().to_string();
    let q = if rx { q0 } else { q0.to_lowercase() };
    let mut hits: Vec<Value> = vec![];
    let find = if q.chars().count() >= 2 { Some(search::make_matcher(&q, rx).map_err(|e| e)?) } else { None };
    let find = match (find, ()) { (f, _) => f };
    if let Some(find) = find {
        let mut seen: std::collections::HashSet<(String, String)> = Default::default();
        let mut mds = rglob_ext(&cfg().root, ".md");
        sort_by_mtime_desc(&mut mds);
        for md in mds {
            let rel = rel_of(&md);
            if rel.components().next().map(|c| c.as_os_str().to_string_lossy().starts_with('.')).unwrap_or(false) { continue; }
            let body = body_after_fm(&read_text_ignore(&md).unwrap_or_default()).to_string();
            let m = find(&body);
            if m.is_some() || find(&stem(&md)).is_some() {
                let s = m.map(|m| snippet_at(&body, m.0)).unwrap_or_default();
                hits.push(obj(vec![("f", folder_of(&md).into()), ("n", stem(&md).into()), ("snippet", s.into())]));
                seen.insert((folder_of(&md), stem(&md)));
            }
            if hits.len() >= 40 { break; }
        }
        if hits.len() < 40 {
            let mut js = rglob_ext(&cfg().root, ".json");
            sort_by_mtime_desc(&mut js);
            for j in js {
                let rel = rel_of(&j);
                let comps: Vec<String> = rel.components().map(|c| c.as_os_str().to_string_lossy().into_owned()).collect();
                if comps.first().map(|c| c.starts_with('.')).unwrap_or(false) || comps.iter().any(|x| x.ends_with(".versions") || x.ends_with(".bases")) || seen.contains(&(folder_of(&j), stem(&j))) { continue; }
                let Ok(doc) = read_json(&j) else { continue };
                if !doc.is_object() { continue; }
                let snip = ocr_snippet_f(&doc, &q, &find).or_else(|| search::element_snippet(&doc, &q, Some(&find)));
                if let Some(s) = snip {
                    hits.push(obj(vec![("f", folder_of(&j).into()), ("n", stem(&j).into()), ("snippet", s.into())]));
                    seen.insert((folder_of(&j), stem(&j)));
                }
                if hits.len() >= 40 { break; }
            }
        }
    }
    ok(Value::Array(hits))
}
fn ocr_snippet_f(doc: &Value, q: &str, find: &search::Find) -> Option<String> { search::ocr_snippet(doc, q, Some(find)) }

// ---------------------------------------------------------------- PUT
fn do_put(req: &mut Req) -> Resp {
    if !req.authed() { return unauth(); }
    match put_route(req) { Ok(r) => r, Err(e) => json_err(e) }
}

fn put_route(req: &mut Req) -> R<Resp> {
    let path = req.path.clone();
    let c = cfg();
    match path.as_str() {
        "/api/asset" => {
            let q = req.qmap();
            let _p = np(req)?;
            let n = req.clen()?;
            if n > 30_000_000 { bad!("asset too large"); }
            let data = req.read_n(n)?;
            store_upload("asset", &q, &data)?;
            okj(vec![("ok", true.into())])
        }
        "/api/inbox" => {
            let n = req.clen()?;
            if n > 30_000_000 { bad!("image too large"); }
            let name = req.q("name");
            let name = if name.is_empty() { format!("shot-{}.png", now() as i64) } else { name };
            let clean = regex::Regex::new(r"[^\w.-]").unwrap().replace_all(&name, "_").to_string();
            let chars: Vec<char> = clean.chars().collect();
            let clean: String = chars[chars.len().saturating_sub(120)..].iter().collect::<String>().trim_start_matches('.').to_string();
            fs::create_dir_all(&c.inbox)?;
            let mut f = c.inbox.join(&clean);
            if f.exists() { f = c.inbox.join(format!("{}-{}{}", stem(&f), now() as i64, suffix(&f))); }
            let data = req.read_n(n)?;
            let tmp = with_name(&f, &format!("{}.tmp", fname(&f)));
            fs::write(&tmp, data)?;
            fs::rename(&tmp, &f)?;
            okj(vec![("ok", true.into()), ("path", f.to_string_lossy().into_owned().into())])
        }
        "/api/pdf" => {
            let q = req.qmap();
            let _p = np(req)?;
            let n = req.clen()?;
            if n > 200_000_000 { bad!("pdf too large"); }
            let data = req.read_n(n)?;
            store_upload("pdf", &q, &data)?;
            okj(vec![("ok", true.into())])
        }
        "/api/upload" => {
            let n = req.clen()?;
            let uid = req.h("x-upload-id").filter(|s| !s.is_empty()).map(String::from).unwrap_or_else(|| req.q("id"));
            let cr = req.h("content-range").unwrap_or("").to_string();
            let q = req.qmap();
            let (code, v) = chunk_upload(&q, &uid, &cr, n as u64, &mut |k| req.read_n(k))?;
            Ok(Resp::Json(code, v))
        }
        "/api/device/frame" => {
            let n = req.clen()?;
            if n > 15_000_000 { bad!("frame too large"); }
            let body = req.read_n(n)?;
            let hd = |k: &str, m: usize| unquote(req.h(k).unwrap_or("")).chars().take(m).collect::<String>();
            let (pkg, title, label) = (hd("x-package", 200), hd("x-title", 300), hd("x-label", 200));
            let mut ts = req.h("x-ts").filter(|s| !s.is_empty()).map(|s| s.trim().parse::<f64>().unwrap_or(0.0)).unwrap_or(0.0) / 1000.0;
            if ts <= 0.0 { ts = now(); }
            let dn = req.device_name();
            let row = write_device_frame(if dn.is_empty() { "device" } else { &dn }, &pkg, &title, &label, ts, &body)?;
            okj(vec![("ok", true.into()), ("file", row["file"].clone())])
        }
        "/api/note" => {
            let q = req.qmap();
            let p = np(req)?;
            let doc = req.body()?;
            if !doc.is_object() { return Err(Err::X("'list' object has no attribute 'get'".into())); }
            if !doc.get("strokes").map(|s| s.is_array()).unwrap_or(false) { bad!("strokes must be a list"); }
            let base_m = q.get("base").filter(|s| !s.is_empty()).and_then(|s| s.trim().parse::<f64>().ok());
            let (doc, merged) = {
                let mut g = lock();
                let r = put_note(&p, doc, base_m)?;
                g.insert(p.clone(), now());
                r
            };
            if req.remote() {
                fs::create_dir_all(c.beat.parent().unwrap())?;
                fs::write(&c.beat, format!("{}/{}\n", folder_of(&p), stem(&p)))?;
            }
            let mut items = vec![("ok", Value::from(true)), ("mtime", mtime(&p)?.into())];
            if merged { items.push(("merged", doc)); }
            okj(items)
        }
        _ => nobody(404, "not found"),
    }
}

// ---------------------------------------------------------------- POST
fn do_post(req: &mut Req) -> Resp {
    if !req.authed() { return unauth(); }
    match post_route(req) { Ok(r) => r, Err(e) => json_err(e) }
}

fn rect_of(b: &Value) -> Vec<f64> {
    match b.get("rect") { Some(Value::Array(a)) => a.iter().map(|v| fnum(Some(v), 0.0)).collect(), _ => vec![0.0, 0.0, 1000.0, 1414.0] }
}
fn exists_or(b: &Value, msg: &str) -> R<PathBuf> {
    let js = note_path(&sget(b, "f"), &sget(b, "n"))?;
    if !js.exists() { bad!("{}", msg); }
    Ok(js)
}

fn post_route(req: &mut Req) -> R<Resp> {
    let c = cfg();
    let path = req.path.clone();
    let b = req.body()?;
    if !b.is_object() { return Err(Err::X("'list' object has no attribute 'get'".into())); }
    if path.starts_with("/api/agent/") { return crate::agentctl::post(&path, b); }
    match path.as_str() {
        "/api/pair/start" | "/api/pair/finish" => { let (code, v) = pair(&path, &b); Ok(Resp::Json(code, v)) }
        "/api/device/activity" => {
            let dn = req.device_name();
            let evs: Vec<Value> = b.get("events").and_then(|e| e.as_array()).cloned().unwrap_or_default();
            record_device_activity(if dn.is_empty() { "device" } else { &dn }, &evs, b.get("battery"));
            okj(vec![("ok", true.into())])
        }
        "/api/todos" => ok(crate::todo::merge(&b)?),
        "/api/folder" => { fs::create_dir_all(c.root.join(safe_folder(&sget(&b, "name"))?))?; okj(vec![("ok", true.into())]) }
        "/api/rmdir" => {
            let d = c.root.join(safe_folder(&sget(&b, "name"))?);
            if d.is_dir() {
                if fs::read_dir(&d)?.next().is_some() { bad!("folder not empty"); }
                fs::remove_dir(&d)?;
            }
            okj(vec![("ok", true.into())])
        }
        "/api/magic" => {
            let js = exists_or(&b, "no such note — let it sync first")?;
            let ask: String = pystr_or(b.get("ask"), "").chars().take(500).collect();
            ok(magic(&js, &rect_of(&b), &ask, &pystr_or(b.get("lang"), ""))?)
        }
        "/api/latex" => {
            let tex = pystr_or(b.get("tex"), "");
            match ext::latex_png(&tex, b.get("dark").map(truthy).unwrap_or(false)) {
                Ok(png) => Ok(Resp::Bytes(200, png, "image/png".into())),
                Err(ext::LatexErr::Missing) => nobody(501, "matplotlib not installed on the laptop"),
                Err(ext::LatexErr::Bad(m)) => bad!("{}", m),
            }
        }
        "/api/draw" => {
            let p = note_path(&sget(&b, "f"), &sget(&b, "n"))?;
            if !p.exists() { bad!("no such note"); }
            let _g = lock();
            let mut doc = read_json(&p)?;
            let o = doc.as_object_mut().ok_or_else(|| Err::X("bad note".into()))?;
            for (k, src) in [("strokes", "strokes"), ("elements", "elements")] {
                let add = b.get(src).and_then(|v| v.as_array()).cloned().unwrap_or_default();
                let e = o.entry(k).or_insert(Value::Array(vec![]));
                if let Some(a) = e.as_array_mut() { a.extend(add); }
            }
            let mut ymax = 0.0f64;
            for s in o["strokes"].as_array().unwrap() { for pt in s.get("pts").and_then(|p| p.as_array()).map(|a| a.as_slice()).unwrap_or(&[]) { ymax = ymax.max(fnum(pt.get(1), 0.0)); } }
            for e in o["elements"].as_array().unwrap() { ymax = ymax.max(fnum(e.get("y"), 0.0) + fnum(e.get("h"), 0.0)); }
            let pages = as_i(o.get("pages"), 1).max((ymax / PAGE_H).floor() as i64 + 1);
            o.insert("pages".into(), pages.into());
            snapshot(&p)?;
            write_atomic(&p, dumps_compact(&doc).as_bytes(), ".json.tmp")?;
            let mut g = _g;
            g.insert(p.clone(), now());
            okj(vec![("ok", true.into()), ("mtime", mtime(&p)?.into())])
        }
        "/api/errorlog" => {
            let js = exists_or(&b, "no such note — let it sync first")?;
            let md: String = pystr_or(b.get("md"), "").chars().take(20000).collect();
            let ask: String = pystr_or(b.get("ask"), "").chars().take(500).collect();
            ok(error_log(&js, &rect_of(&b), &md, &ask)?)
        }
        "/api/chat/stream" => {
            let js = if truthy_o(b.get("n")) { Some(note_path(&sget(&b, "f"), &sget(&b, "n"))?) } else { None };
            if let Some(j) = &js { if !j.exists() { bad!("no such note — let it sync first"); } }
            let msgs = b.get("messages").and_then(|m| m.as_array()).cloned().unwrap_or_default();
            let prep = chat_prepare(js.as_deref(), &msgs, b.get("web").map(truthy).unwrap_or(false), b.get("images"), &pystr_or(b.get("style"), "step"), &pystr_or(b.get("length"), "medium"))?;
            Ok(Resp::Stream(Box::new(move |w| {
                let mut dead = false;
                let (text, source) = if !prep.images.is_empty() {
                    match vision(&prep.prompt, &prep.images) {
                        Ok(t) => { dead = sse(w, &obj(vec![("d", t.clone().into())])).is_err(); (t, "omniroute:freellm-vision".to_string()) }
                        Err(_) => { return sse(w, &obj(vec![("md", "I couldn't read the attached image(s) right now (vision model unavailable) — try again in a minute.".into()), ("model", "none".into()), ("done", true.into())])); }
                    }
                } else {
                    crate::llm::complete_stream(&prep.prompt, &[], "best", &mut |d| { if !dead && sse(w, &obj(vec![("d", d.into())])).is_err() { dead = true; } !dead })
                };
                if dead { return Ok(()); }
                let mut fin = chat_finish(&prep, &text, &source);
                if let Some(o) = fin.as_object_mut() { o.insert("done".into(), true.into()); }
                sse(w, &fin)
            })))
        }
        "/api/magic/stream" => {
            let js = exists_or(&b, "no such note — let it sync first")?;
            let ask: String = pystr_or(b.get("ask"), "").chars().take(500).collect();
            let (rect, lang) = (rect_of(&b), pystr_or(b.get("lang"), ""));
            Ok(Resp::Stream(Box::new(move |w| {
                let mut dead = false;
                let r = magic_stream(&js, &rect, &ask, &lang, &mut |d| { if !dead && sse(w, &obj(vec![("d", d.into())])).is_err() { dead = true; } !dead });
                if dead { return Ok(()); }
                match r {
                    Ok(mut fin) => { if let Some(o) = fin.as_object_mut() { o.insert("done".into(), true.into()); } sse(w, &fin) }
                    Err(e) => sse(w, &obj(vec![("error", format!("{:?}", e).into()), ("done", true.into())])),
                }
            })))
        }
        "/api/chat" => {
            let js = if truthy_o(b.get("n")) { Some(note_path(&sget(&b, "f"), &sget(&b, "n"))?) } else { None };
            if let Some(j) = &js { if !j.exists() { bad!("no such note — let it sync first"); } }
            let msgs = b.get("messages").and_then(|m| m.as_array()).cloned().unwrap_or_default();
            ok(chat(js.as_deref(), &msgs, b.get("web").map(truthy).unwrap_or(false), b.get("images"), &pystr_or(b.get("style"), "step"), &pystr_or(b.get("length"), "medium"), &vision)?)
        }
        "/api/podcast" => {
            let js = exists_or(&b, "no such note — let it sync first")?;
            ok(podcast::status(&js, true, &pystr_or(b.get("length"), "auto"), &pystr_or(b.get("voice"), "female"), b.get("regen").map(truthy).unwrap_or(false))?)
        }
        "/api/clip" => ok(crate::web::clip_page(pystr_or(b.get("url"), "").trim())?),
        "/api/quiz" => {
            let js = exists_or(&b, "no such note — let it sync first")?;
            let n = match b.get("count") { None => 6, Some(Value::Number(n)) => n.as_f64().unwrap_or(6.0) as i64, Some(Value::String(s)) => s.trim().parse::<i64>().map_err(|_| Err::V(format!("invalid literal for int() with base 10: {}", py_repr(s))))?, Some(Value::Bool(x)) => *x as i64, Some(_) => return Err(Err::X("int() argument must be a string or a real number".into())) };
            ok(quiz(&js, n, &pystr_or(b.get("difficulty"), "medium"), &pystr_or(b.get("types"), "single"))?)
        }
        "/api/autoname" => { let js = exists_or(&b, "no such note — let it sync first")?; ok(autoname(&js)?) }
        "/api/transcribe" => {
            let js = note_path(&sget(&b, "f"), &sget(&b, "n"))?;
            let file = safe(&pystr_or(b.get("file"), ""))?;
            if !with_suffix(&js, ".assets").join(&file).exists() { return nobody(409, "recording hasn't synced to the laptop yet — try again shortly"); }
            ok(transcribe_audio(&js, &file, &|a| stt_audio(a))?)
        }
        "/api/versions/restore" => {
            let p = note_path(&sget(&b, "f"), &sget(&b, "n"))?;
            let v = with_suffix(&p, ".versions").join(format!("{}.json", safe(&pystr_or(b.get("id"), ""))?));
            if !v.exists() { bad!("no such version"); }
            snapshot(&p)?;
            copy2(&v, &p)?;
            utime_now(&p);
            lock().insert(p.clone(), now());
            okj(vec![("ok", true.into()), ("mtime", mtime(&p)?.into())])
        }
        "/api/ai/generate" => {
            let js = note_path(&sget(&b, "f"), &sget(&b, "n"))?;
            let name = pystr_or(b.get("tab"), "").trim().to_string();
            let custom = b.get("instructions").filter(|v| truthy(v)).map(|v| pystr(Some(v)));
            if !js.exists() { bad!("no such note"); }
            if template(&name).is_none() && !(!name.is_empty() && custom.is_some() && name_ok(&name)) { bad!("unknown template"); }
            ai_job_set(&format!("{}/{}/{}", folder_of(&js), stem(&js), name), "running");
            std::thread::spawn(move || generate_tab(&js, &name, custom.as_deref()));
            okj(vec![("ok", true.into()), ("status", "running".into())])
        }
        "/api/ai/delete" => {
            let js = note_path(&sget(&b, "f"), &sget(&b, "n"))?;
            let _ = fs::remove_file(with_suffix(&js, ".ai").join(format!("{}.md", slug(&pystr_or(b.get("tab"), "")))));
            okj(vec![("ok", true.into())])
        }
        "/api/command" => {
            let t = b.get("type").and_then(|t| t.as_str());
            if t != Some("open") && t != Some("sync") { bad!("unknown command"); }
            if crate::agentctl::legacy_command(&b) { return okj(vec![("ok", true.into())]); }   // new app builds long-poll /api/agent/next
            let _g = lock();
            let mut cmds = if c.commands.exists() { match read_json(&c.commands)? { Value::Array(a) => a, _ => vec![] } } else { vec![] };
            let mut cmd = b.as_object().cloned().unwrap();
            cmd.insert("at".into(), now().into());
            cmds.push(Value::Object(cmd));
            let keep = cmds.len().saturating_sub(20);
            fs::create_dir_all(c.commands.parent().unwrap())?;
            fs::write(&c.commands, dumps(&Value::Array(cmds[keep..].to_vec())))?;
            okj(vec![("ok", true.into())])
        }
        "/api/move" => { move_note(&b)?; okj(vec![("ok", true.into())]) }
        "/api/restore" => ok(restore(&b)?),
        "/api/presence" => {
            let mut b = b;
            let received = now();
            let dn = req.device_name();
            {
                let o = b.as_object_mut().unwrap();
                o.insert("received".into(), received.into());
                o.insert("remote".into(), req.remote().into());
                o.insert("device".into(), dn.clone().into());
            }
            // Two apps post here: Ink ("source":"ink": open note, last stroke) and Watchtower
            // ("source":"watchtower": screen_on, foreground package, battery). Merge into the previous
            // report of the same device so neither wipes the other's fields; a different device starts fresh.
            let has_screen = b.get("screen_on").is_some();
            if let Ok(Value::Object(prev)) = read_json(&c.presence) {
                if pystr(prev.get("device")) == dn {
                    let mut m = prev;
                    for (k, v) in b.as_object().unwrap() { m.insert(k.clone(), v.clone()); }
                    b = Value::Object(m);
                }
            }
            if !dn.is_empty() && has_screen { touch_device_live(&dn, vec![("screen_on", b.get("screen_on").map(truthy).unwrap_or(false).into()), ("presence_at", received.into())]); }
            fs::create_dir_all(c.presence.parent().unwrap())?;
            let tmp = with_suffix(&c.presence, ".tmp");
            fs::write(&tmp, dumps(&b))?;
            fs::rename(&tmp, &c.presence)?;
            if truthy_o(b.get("note")) && now() * 1000.0 - fnum(b.get("last_stroke_ms"), 0.0) < 60_000.0 {
                fs::create_dir_all(c.beat.parent().unwrap())?;
                fs::write(&c.beat, format!("{}\n", pystr(b.get("note"))))?;
            }
            okj(vec![("ok", true.into())])
        }
        "/api/diag" => {
            fs::create_dir_all(c.diag.parent().unwrap())?;
            let mut row = Map::new();
            row.insert("at".into(), strftime("%H:%M:%S").into());
            for (k, v) in b.as_object().unwrap() { row.insert(k.clone(), v.clone()); }
            let mut f = fs::OpenOptions::new().append(true).create(true).open(&c.diag)?;
            f.write_all(format!("{}\n", dumps(&Value::Object(row))).as_bytes())?;
            okj(vec![("ok", true.into())])
        }
        "/api/delete" => { delete_note(&b)?; okj(vec![("ok", true.into())]) }
        _ => nobody(404, "not found"),
    }
}
fn pystr_or(v: Option<&Value>, d: &str) -> String { match v { None => d.to_string(), o => pystr(o) } }
