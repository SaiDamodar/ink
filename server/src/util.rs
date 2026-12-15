//! Errors, Python-flavoured helpers, name safety, time, query strings.
use crate::cfg::cfg;
use serde_json::Value;
use std::fs;
use std::io;
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

#[derive(Debug)]
pub enum Err {
    /// Python ValueError: answered as 400 {"error": msg}
    V(String),
    /// anything else (Python: uncaught exception): answered as 500
    X(String),
}
pub type R<T> = Result<T, Err>;
impl From<io::Error> for Err { fn from(e: io::Error) -> Self { Err::X(e.to_string()) } }
impl From<serde_json::Error> for Err { fn from(e: serde_json::Error) -> Self { Err::V(e.to_string()) } }
impl std::fmt::Display for Err {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        match self { Err::V(s) | Err::X(s) => write!(f, "{}", s) }
    }
}
#[macro_export]
macro_rules! bad { ($($t:tt)*) => { return Err($crate::util::Err::V(format!($($t)*))) } }
pub fn verr<T>(s: impl Into<String>) -> R<T> { Err(Err::V(s.into())) }

// ---------------------------------------------------------------- time
pub fn now() -> f64 {
    let d = SystemTime::now().duration_since(UNIX_EPOCH).unwrap();
    d.as_secs() as f64 + d.subsec_nanos() as f64 * 1e-9
}
pub fn strftime(fmt: &str) -> String { chrono::Local::now().format(fmt).to_string() }
pub fn strftime_at(fmt: &str, ts: f64) -> String {
    use chrono::TimeZone;
    let secs = ts.floor() as i64;
    let ns = ((ts - ts.floor()) * 1e9) as u32;
    chrono::Local.timestamp_opt(secs, ns).single().unwrap_or_else(|| chrono::Local::now()).format(fmt).to_string()
}
pub fn mtime(p: &Path) -> io::Result<f64> {
    let m = fs::metadata(p)?;
    Ok(m.mtime() as f64 + m.mtime_nsec() as f64 * 1e-9)
}
pub fn mtime_ns(p: &Path) -> io::Result<i128> {
    let m = fs::metadata(p)?;
    Ok(m.mtime() as i128 * 1_000_000_000 + m.mtime_nsec() as i128)
}
pub fn set_mtime(p: &Path, t: SystemTime) {
    if let Ok(f) = fs::OpenOptions::new().write(true).open(p) { let _ = f.set_modified(t); }
}
/// shutil.copy2: copy + mtime
pub fn copy2(src: &Path, dst: &Path) -> io::Result<()> {
    fs::copy(src, dst)?;
    if let Ok(t) = fs::metadata(src).and_then(|m| m.modified()) { set_mtime(dst, t); }
    Ok(())
}
pub fn utime_now(p: &Path) { set_mtime(p, SystemTime::now()); }

// ---------------------------------------------------------------- python-ish numbers
pub fn py_round(x: f64) -> i64 { x.round_ties_even() as i64 }
pub fn truthy(v: &Value) -> bool {
    match v {
        Value::Null => false,
        Value::Bool(b) => *b,
        Value::Number(n) => n.as_f64().map(|f| f != 0.0).unwrap_or(true),
        Value::String(s) => !s.is_empty(),
        Value::Array(a) => !a.is_empty(),
        Value::Object(o) => !o.is_empty(),
    }
}
pub fn truthy_o(v: Option<&Value>) -> bool { v.map(truthy).unwrap_or(false) }
/// float(x) as leniently as we dare
pub fn fnum(v: Option<&Value>, d: f64) -> f64 {
    match v {
        Some(Value::Number(n)) => n.as_f64().unwrap_or(d),
        Some(Value::String(s)) => s.trim().parse().unwrap_or(d),
        Some(Value::Bool(b)) => if *b { 1.0 } else { 0.0 },
        _ => d,
    }
}
pub fn as_i(v: Option<&Value>, d: i64) -> i64 {
    match v {
        Some(Value::Number(n)) => n.as_i64().unwrap_or_else(|| n.as_f64().map(|f| f as i64).unwrap_or(d)),
        Some(Value::String(s)) => s.trim().parse().unwrap_or(d),
        Some(Value::Bool(b)) => *b as i64,
        _ => d,
    }
}
/// str(x) for the values we meet
pub fn pystr(v: Option<&Value>) -> String {
    match v {
        None | Some(Value::Null) => "None".into(),
        Some(Value::String(s)) => s.clone(),
        Some(Value::Bool(b)) => if *b { "True".into() } else { "False".into() },
        Some(Value::Number(n)) => crate::pyjson::num_repr(n),
        Some(x) => crate::pyjson::dumps(x),
    }
}
pub fn sget(v: &Value, k: &str) -> String {
    match v.get(k) { Some(Value::String(s)) => s.clone(), _ => String::new() }
}
pub fn sget_or(v: &Value, k: &str, d: &str) -> String {
    match v.get(k) { Some(Value::String(s)) => s.clone(), Some(Value::Null) | None => d.to_string(), Some(x) => pystr(Some(x)) }
}
/// Python == between JSON values (1 == 1.0)
pub fn py_eq(a: &Value, b: &Value) -> bool {
    match (a, b) {
        (Value::Number(x), Value::Number(y)) => x.as_f64() == y.as_f64(),
        (Value::Array(x), Value::Array(y)) => x.len() == y.len() && x.iter().zip(y).all(|(p, q)| py_eq(p, q)),
        (Value::Object(x), Value::Object(y)) => x.len() == y.len() && x.iter().all(|(k, v)| y.get(k).map(|w| py_eq(v, w)).unwrap_or(false)),
        (Value::Bool(x), Value::Number(y)) | (Value::Number(y), Value::Bool(x)) => y.as_f64() == Some(*x as i64 as f64),
        _ => a == b,
    }
}

// ---------------------------------------------------------------- names
fn is_w(c: char) -> bool { c.is_alphanumeric() || c == '_' }
pub fn name_ok(s: &str) -> bool {
    let n = s.chars().count();
    if n == 0 || n > 80 { return false; }
    let mut it = s.chars();
    if !is_w(it.next().unwrap()) { return false; }
    it.all(|c| is_w(c) || matches!(c, ' ' | '.' | ',' | '(' | ')' | '&' | '+' | '-'))
}
pub fn safe(name: &str) -> R<String> {
    if name.is_empty() || !name_ok(name) || name.trim() != name {
        return verr(format!("bad name: {}", py_repr(name)));
    }
    Ok(name.to_string())
}
pub fn py_repr(s: &str) -> String {
    let q = if s.contains('\'') && !s.contains('"') { '"' } else { '\'' };
    let mut o = String::new();
    o.push(q);
    for c in s.chars() {
        match c {
            '\\' => o.push_str("\\\\"),
            '\n' => o.push_str("\\n"),
            '\r' => o.push_str("\\r"),
            '\t' => o.push_str("\\t"),
            c if c == q => { o.push('\\'); o.push(c); }
            c if (c as u32) < 0x20 || c as u32 == 0x7f => o.push_str(&format!("\\x{:02x}", c as u32)),
            c => o.push(c),
        }
    }
    o.push(q);
    o
}
pub fn safe_folder(folder: &str) -> R<String> {
    let parts: Vec<&str> = folder.split('/').collect();
    if !(1..=6).contains(&parts.len()) { return verr(format!("bad folder: {}", py_repr(folder))); }
    let mut v = vec![];
    for p in parts { v.push(safe(p)?); }
    Ok(v.join("/"))
}
pub fn note_path(folder: &str, note: &str) -> R<PathBuf> {
    let base = if folder.is_empty() { cfg().root.clone() } else { cfg().root.join(safe_folder(folder)?) };
    Ok(base.join(format!("{}.json", safe(note)?)))
}

// ---------------------------------------------------------------- path pieces (pathlib semantics)
pub fn fname(p: &Path) -> String { p.file_name().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default() }
pub fn suffix_of(name: &str) -> &str {
    match name.rfind('.') { Some(i) if i > 0 && i + 1 < name.len() => &name[i..], _ => "" }
}
pub fn stem(p: &Path) -> String {
    let n = fname(p);
    let s = suffix_of(&n);
    n[..n.len() - s.len()].to_string()
}
pub fn suffix(p: &Path) -> String { suffix_of(&fname(p)).to_string() }
pub fn with_suffix(p: &Path, ext: &str) -> PathBuf {
    let n = fname(p);
    let s = suffix_of(&n);
    p.with_file_name(format!("{}{}", &n[..n.len() - s.len()], ext))
}
pub fn with_name(p: &Path, name: &str) -> PathBuf { p.with_file_name(name) }
pub fn folder_of(p: &Path) -> String {
    match p.parent().and_then(|x| x.strip_prefix(&cfg().root).ok()) {
        Some(r) => r.to_string_lossy().into_owned(),
        None => String::new(),
    }
}
pub fn rel_of(p: &Path) -> PathBuf { p.strip_prefix(&cfg().root).map(|x| x.to_path_buf()).unwrap_or_else(|_| p.to_path_buf()) }

/// Path.rglob(pattern-by-suffix): every entry under root whose name ends with `ext` (files and dirs), no symlink following
pub fn rglob_ext(root: &Path, ext: &str) -> Vec<PathBuf> {
    let mut out = vec![];
    let mut stack = vec![root.to_path_buf()];
    while let Some(d) = stack.pop() {
        let rd = match fs::read_dir(&d) { Ok(r) => r, Err(_) => continue };
        for e in rd.flatten() {
            let p = e.path();
            let ft = match e.file_type() { Ok(t) => t, Err(_) => continue };
            if fname(&p).ends_with(ext) { out.push(p.clone()); }
            if ft.is_dir() { stack.push(p); }
        }
    }
    out
}
pub fn sort_by_mtime_desc(v: &mut Vec<PathBuf>) {
    let mut keyed: Vec<(f64, PathBuf)> = v.drain(..).map(|p| (mtime(&p).unwrap_or(0.0), p)).collect();
    keyed.sort_by(|a, b| b.0.partial_cmp(&a.0).unwrap_or(std::cmp::Ordering::Equal));
    v.extend(keyed.into_iter().map(|x| x.1));
}
pub fn glob_children(d: &Path, ext: &str) -> Vec<PathBuf> {
    let mut v: Vec<PathBuf> = fs::read_dir(d).map(|r| r.flatten().map(|e| e.path()).filter(|p| fname(p).ends_with(ext) && fname(p).len() > ext.len()).collect()).unwrap_or_default();
    v.sort();
    v
}

// ---------------------------------------------------------------- text
/// bytes -> str with errors="ignore"
pub fn decode_ignore(b: &[u8]) -> String {
    let mut out = String::with_capacity(b.len());
    let mut rest = b;
    loop {
        match std::str::from_utf8(rest) {
            Ok(s) => { out.push_str(s); break; }
            Err(e) => {
                out.push_str(std::str::from_utf8(&rest[..e.valid_up_to()]).unwrap());
                let skip = e.error_len().unwrap_or(rest.len() - e.valid_up_to());
                rest = &rest[e.valid_up_to() + skip..];
            }
        }
    }
    out
}
pub fn read_text_ignore(p: &Path) -> io::Result<String> { Ok(decode_ignore(&fs::read(p)?)) }
pub fn read_text(p: &Path) -> R<String> {
    let b = fs::read(p)?;
    String::from_utf8(b).map_err(|e| Err::V(format!("utf-8 codec can't decode: {}", e)))
}
pub fn read_json(p: &Path) -> R<Value> { Ok(serde_json::from_str(&read_text(p)?)?) }
pub fn write_atomic(p: &Path, data: &[u8], tmp_ext: &str) -> io::Result<()> {
    let tmp = with_suffix(p, tmp_ext);
    fs::write(&tmp, data)?;
    fs::rename(&tmp, p)
}
/// text.split("---", 2)[-1]
pub fn body_after_fm(t: &str) -> &str { t.splitn(3, "---").last().unwrap_or("") }
pub fn strip_embeds(t: &str) -> String {
    static RX: std::sync::OnceLock<regex::Regex> = std::sync::OnceLock::new();
    RX.get_or_init(|| regex::Regex::new(r"!\[\[[^\]]*\]\]").unwrap()).replace_all(t, "").trim().to_string()
}
pub fn char_slice(s: &str, a: i64, b: i64) -> String {
    let a = a.max(0) as usize;
    let b = b.max(0) as usize;
    s.chars().skip(a).take(b.saturating_sub(a)).collect()
}
pub fn snippet_at(text: &str, start_char: usize) -> String {
    let a = start_char as i64 - 40;
    char_slice(text, a, start_char as i64 + 80).replace('\n', " ").trim().to_string()
}

pub fn tmpfile(suffix: &str) -> PathBuf {
    use std::sync::atomic::{AtomicU64, Ordering};
    static N: AtomicU64 = AtomicU64::new(0);
    let n = N.fetch_add(1, Ordering::Relaxed);
    let t = SystemTime::now().duration_since(UNIX_EPOCH).unwrap().subsec_nanos();
    let p = std::env::temp_dir().join(format!("ink-{}-{}-{}{}", std::process::id(), n, t, suffix));
    let _ = fs::write(&p, b"");
    p
}
pub fn tmpdir(prefix: &str) -> PathBuf {
    let p = tmpfile("");
    let _ = fs::remove_file(&p);
    let d = p.with_file_name(format!("{}{}", prefix, fname(&p)));
    let _ = fs::create_dir_all(&d);
    d
}

// ---------------------------------------------------------------- urls
pub fn quote(s: &str) -> String {
    let mut o = String::new();
    for b in s.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'_' | b'.' | b'-' | b'~' | b'/') { o.push(b as char); } else { o.push_str(&format!("%{:02X}", b)); }
    }
    o
}
pub fn quote_plus_all(s: &str) -> String {
    let mut o = String::new();
    for b in s.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'_' | b'.' | b'-' | b'~') { o.push(b as char); }
        else if b == b' ' { o.push('+'); } else { o.push_str(&format!("%{:02X}", b)); }
    }
    o
}
pub fn unquote(s: &str) -> String {
    let b = s.as_bytes();
    let mut o = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            let h = |c: u8| (c as char).to_digit(16);
            if let (Some(a), Some(c)) = (h(b[i + 1]), h(b[i + 2])) { o.push((a * 16 + c) as u8); i += 3; continue; }
        }
        o.push(b[i]);
        i += 1;
    }
    String::from_utf8_lossy(&o).into_owned()
}
/// {k: v[0]} of parse_qs (blank values dropped)
pub fn parse_qs(q: &str) -> Vec<(String, String)> {
    let mut out: Vec<(String, String)> = vec![];
    for tok in q.split('&') {
        if tok.is_empty() { continue; }
        let Some((k, v)) = tok.split_once('=') else { continue };
        if v.is_empty() { continue; }
        let k = unquote(&k.replace('+', " "));
        let v = unquote(&v.replace('+', " "));
        if !out.iter().any(|(kk, _)| *kk == k) { out.push((k, v)); }
    }
    out
}

// ---------------------------------------------------------------- subprocess with timeout
pub struct Out { pub code: i32, pub stdout: Vec<u8>, pub stderr: Vec<u8> }
impl Out {
    pub fn out(&self) -> String { String::from_utf8_lossy(&self.stdout).into_owned() }
    pub fn err(&self) -> String { String::from_utf8_lossy(&self.stderr).into_owned() }
}
/// subprocess.run(capture_output=True, timeout=...): None on spawn failure; code -1 on timeout
pub fn run_cmd(cmd: &mut std::process::Command, input: Option<&[u8]>, timeout_s: f64) -> Option<Out> {
    use std::io::{Read, Write};
    use std::process::Stdio;
    cmd.stdout(Stdio::piped()).stderr(Stdio::piped()).stdin(if input.is_some() { Stdio::piped() } else { Stdio::null() });
    let mut ch = cmd.spawn().ok()?;
    if let (Some(data), Some(mut si)) = (input, ch.stdin.take()) {
        let data = data.to_vec();
        std::thread::spawn(move || { let _ = si.write_all(&data); });
    }
    let mut so = ch.stdout.take()?;
    let mut se = ch.stderr.take()?;
    let t1 = std::thread::spawn(move || { let mut b = vec![]; let _ = so.read_to_end(&mut b); b });
    let t2 = std::thread::spawn(move || { let mut b = vec![]; let _ = se.read_to_end(&mut b); b });
    let t0 = std::time::Instant::now();
    let code = loop {
        match ch.try_wait() {
            Ok(Some(st)) => break st.code().unwrap_or(-1),
            Ok(None) => {
                if t0.elapsed().as_secs_f64() > timeout_s { let _ = ch.kill(); let _ = ch.wait(); break -1; }
                std::thread::sleep(std::time::Duration::from_millis(20));
            }
            Err(_) => break -1,
        }
    };
    Some(Out { code, stdout: t1.join().unwrap_or_default(), stderr: t2.join().unwrap_or_default() })
}
