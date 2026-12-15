//! Device keys, pairing, own-ip detection, Android live activity + frames.
use crate::cfg::cfg;
use crate::pyjson::*;
use crate::util::*;
use serde_json::{Map, Value};
use std::collections::{HashMap, HashSet};
use std::fs;
use std::io::Read;
use std::sync::{Mutex, OnceLock};

pub const PUBLIC: [&str; 3] = ["/api/version", "/api/pair/start", "/api/pair/finish"];

pub fn rand_bytes(n: usize) -> Vec<u8> {
    let mut b = vec![0u8; n];
    if let Ok(mut f) = fs::File::open("/dev/urandom") { let _ = f.read_exact(&mut b); }
    b
}
pub fn rand_hex(n: usize) -> String { rand_bytes(n).iter().map(|b| format!("{:02x}", b)).collect() }
fn token_urlsafe(n: usize) -> String {
    use base64::Engine;
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(rand_bytes(n))
}

// ---------------------------------------------------------------- own ips
static OWN: Mutex<(Option<HashSet<String>>, f64)> = Mutex::new((None, 0.0));
pub fn own_ips() -> HashSet<String> {
    let mut g = OWN.lock().unwrap_or_else(|e| e.into_inner());
    if now() - g.1 > 60.0 || g.0.is_none() {
        let mut set: HashSet<String> = g.0.take().unwrap_or_default();
        if let Some(o) = run_cmd(std::process::Command::new("ip").args(["-j", "addr"]), None, 3.0) {
            if let Ok(v) = serde_json::from_slice::<Value>(&o.stdout) {
                let mut s2 = HashSet::new();
                for i in v.as_array().cloned().unwrap_or_default() {
                    for a in i.get("addr_info").and_then(|a| a.as_array()).cloned().unwrap_or_default() {
                        if let Some(l) = a.get("local").and_then(|l| l.as_str()) { s2.insert(l.to_string()); }
                    }
                }
                set = s2;
            }
        }
        set.insert("127.0.0.1".into());
        set.insert("::1".into());
        *g = (Some(set), now());
    }
    g.0.clone().unwrap()
}

// ---------------------------------------------------------------- devices
pub fn devices() -> Map<String, Value> {
    fs::read_to_string(&cfg().devices).ok().and_then(|t| serde_json::from_str::<Value>(&t).ok()).and_then(|v| v.as_object().cloned()).unwrap_or_default()
}
pub fn bearer(auth: Option<&str>) -> String {
    let a = auth.unwrap_or("");
    a.strip_prefix("Bearer ").unwrap_or(a).trim().to_string()
}
pub fn key_valid(key: &str) -> bool { !key.is_empty() && devices().contains_key(key) }
pub fn device_name(auth: Option<&str>) -> String {
    let key = bearer(auth);
    devices().get(&key).and_then(|d| d.get("device")).map(|d| pystr(Some(d))).unwrap_or_default()
}

struct Pair { code: String, until: f64, tries: i64, device: String }
fn pair_state() -> std::sync::MutexGuard<'static, Pair> {
    static P: OnceLock<Mutex<Pair>> = OnceLock::new();
    P.get_or_init(|| Mutex::new(Pair { code: String::new(), until: 0.0, tries: 0, device: String::new() })).lock().unwrap_or_else(|e| e.into_inner())
}

pub fn announce_code(code: &str, device: &str) {
    if let Ok(f) = std::env::var("INK_ANNOUNCE_FILE") {
        if !f.is_empty() { let _ = fs::write(f, format!("{}\t{}\n", code, device)); return; }
    }
    let msg = format!("Pairing code for Ink on {}: {}\n(valid 5 minutes — ignore it if you didn't ask)", device, code);
    eprintln!("ink-server: pairing code for {}: {} (valid 5 minutes)", device, code);
    let script = "import sys; sys.path.insert(0, sys.argv[1]); from focusguard import overlay; overlay.show('Ink pairing code', f'{sys.argv[2]} wants to sync.\\n\\n{sys.argv[3]}', seconds=120)";
    let r = run_cmd(std::process::Command::new("python3").args(["-c", script]).arg(&cfg().fg).arg(device).arg(code), None, 30.0);
    if r.as_ref().map(|r| r.code != 0).unwrap_or(true) { eprintln!("pair overlay: {}", r.map(|r| r.err()).unwrap_or_default()); }
    let env: HashMap<String, String> = fs::read_to_string(crate::llm::env_path()).unwrap_or_default().lines()
        .filter(|l| l.contains('=') && !l.starts_with('#')).filter_map(|l| l.split_once('=')).map(|(a, b)| (a.to_string(), b.to_string())).collect();
    let clean = |k: &str| env.get(k).map(|v| v.trim().trim_matches('"').to_string()).unwrap_or_default();
    let (tok, chat) = (clean("INK_TELEGRAM_TOKEN"), clean("INK_TELEGRAM_CHAT_ID"));
    if !tok.is_empty() && !chat.is_empty() {
        let body = format!("chat_id={}&text={}", quote_plus_all(&chat), quote_plus_all(&msg));
        if let Err(e) = ureq::post(&format!("https://api.telegram.org/bot{}/sendMessage", tok)).timeout(std::time::Duration::from_secs(10)).set("Content-Type", "application/x-www-form-urlencoded").send_string(&body) {
            eprintln!("pair telegram: {}", e);
        }
    }
}

pub fn pair(path: &str, b: &Value) -> (u16, Value) {
    let device: String = match b.get("device") { Some(v) => pystr(Some(v)), None => "a device".into() }.chars().take(60).collect();
    let mut st = pair_state();
    if path == "/api/pair/start" {
        if now() < st.until - 240.0 { return (200, obj(vec![("ok", true.into()), ("again", true.into())])); }
        let n = u64::from_le_bytes(rand_bytes(8).try_into().unwrap()) % 1_000_000;
        st.code = format!("{:06}", n);
        st.until = now() + 300.0;
        st.tries = 0;
        st.device = device.clone();
        let code = st.code.clone();
        std::thread::spawn(move || announce_code(&code, &device));
        return (200, obj(vec![("ok", true.into())]));
    }
    let code = match b.get("code") { Some(v) => pystr(Some(v)), None => String::new() }.trim().to_string();
    if st.code.is_empty() || now() > st.until { return (403, obj(vec![("error", "code expired — ask for a new one".into())])); }
    let eq = code.len() == st.code.len() && code.bytes().zip(st.code.bytes()).fold(0u8, |a, (x, y)| a | (x ^ y)) == 0;
    if !eq {
        st.tries += 1;
        if st.tries >= 5 { st.code = String::new(); st.until = 0.0; }
        return (403, obj(vec![("error", "wrong code".into())]));
    }
    let key = token_urlsafe(32);
    let mut d = devices();
    d.insert(key.clone(), obj(vec![("device", (if st.device.is_empty() { device } else { st.device.clone() }).into()), ("paired", strftime("%Y-%m-%d %H:%M").into())]));
    let dev = &cfg().devices;
    let _ = fs::create_dir_all(dev.parent().unwrap());
    let tmp = with_suffix(dev, ".tmp");
    let _ = fs::write(&tmp, dumps_indent(&Value::Object(d), 1));
    let _ = fs::set_permissions(&tmp, std::os::unix::fs::PermissionsExt::from_mode(0o600));
    let _ = fs::rename(&tmp, dev);
    st.code = String::new();
    st.until = 0.0;
    (200, obj(vec![("ok", true.into()), ("key", key.into())]))
}

// ---------------------------------------------------------------- InkWatch live activity
static LIVE_LOCK: Mutex<()> = Mutex::new(());
static PRIV_CACHE: Mutex<Vec<((String, String, String), bool)>> = Mutex::new(Vec::new());

/// The one place that decides privacy: an optional external gate (a `focusguard` Python package under INK_FG). Any failure counts as private (fails closed).
pub fn classify_private(title: &str, package: &str, label: &str) -> bool {
    let k = (title.to_string(), package.to_string(), label.to_string());
    {
        let c = PRIV_CACHE.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(h) = c.iter().find(|x| x.0 == k) { return h.1; }
    }
    let script = "import sys; sys.path.insert(0, sys.argv[1]); from focusguard import privacy; sys.exit(1 if privacy.is_private(f'{sys.argv[2]} {sys.argv[3]}', sys.argv[4]) else 0)";
    let r = run_cmd(std::process::Command::new("python3").args(["-c", script]).arg(&cfg().fg).arg(title).arg(label).arg(package), None, 20.0);
    let res = match r { Some(o) => o.code != 0, None => true };
    let mut c = PRIV_CACHE.lock().unwrap_or_else(|e| e.into_inner());
    if c.len() > 512 { c.clear(); }
    c.push((k, res));
    res
}

pub fn device_slug(device: &str) -> String {
    let s = regex::Regex::new(r"[^\w-]+").unwrap().replace_all(device.trim(), "-").trim_matches('-').to_string();
    if s.is_empty() { "device".into() } else { s }
}

pub fn touch_device_live(device: &str, fields: Vec<(&str, Value)>) {
    let _g = LIVE_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let path = &cfg().devices_live;
    let mut data: Map<String, Value> = fs::read_to_string(path).ok().and_then(|t| serde_json::from_str::<Value>(&t).ok()).and_then(|v| v.as_object().cloned()).unwrap_or_default();
    let mut row: Map<String, Value> = data.get(device).and_then(|r| r.as_object().cloned()).unwrap_or_default();
    if !row.contains_key("changed_at") || ["package", "title"].iter().any(|k| fields.iter().any(|(fk, fv)| fk == k && row.get(*k).map(|r| !py_eq(r, fv)).unwrap_or(true))) {
        row.insert("changed_at".into(), now().into());
    }
    for (k, v) in fields { row.insert(k.to_string(), v); }
    row.insert("last_seen".into(), now().into());
    data.insert(device.to_string(), Value::Object(row));
    let _ = fs::create_dir_all(path.parent().unwrap());
    let tmp = with_suffix(path, ".tmp");
    let _ = fs::write(&tmp, dumps(&Value::Object(data)));
    let _ = fs::rename(&tmp, path);
}

pub fn record_device_activity(device: &str, events: &[Value], battery: Option<&Value>) {
    let tail = &events[events.len().saturating_sub(200)..];
    let mut last: Option<(String, String, String)> = None;
    for ev in tail {
        if !ev.is_object() { continue; }
        let g = |k: &str, n: usize| -> String { match ev.get(k) { None => String::new(), v => pystr(v) }.chars().take(n).collect() };
        last = Some((g("package", 200), g("label", 200), g("title", 300)));
    }
    let Some((pkg, label, title)) = last else { return };
    let private = classify_private(&title, &pkg, &label);
    let mut f: Vec<(&str, Value)> = vec![("package", pkg.into()), ("label", label.into()), ("title", title.into()), ("private", private.into())];
    if let Some(b) = battery.filter(|b| !b.is_null()) { f.push(("battery", b.clone())); }
    touch_device_live(device, f);
}

pub fn write_device_frame(device: &str, pkg: &str, title: &str, label: &str, ts: f64, body: &[u8]) -> R<Value> {
    if body.is_empty() { return verr("empty frame"); }
    let slug = device_slug(device);
    let d = cfg().recall_root.join(strftime_at("%Y-%m-%d", ts));
    fs::create_dir_all(&d)?;
    let hhmmss = strftime_at("%H-%M-%S", ts);
    let mut name = format!("{}-{}.jpg", slug, hhmmss);
    let mut fpath = d.join(&name);
    let mut i = 1;
    while fpath.exists() { name = format!("{}-{}-{}.jpg", slug, hhmmss, i); fpath = d.join(&name); i += 1; }
    fs::write(&fpath, body)?;
    let private = classify_private(title, pkg, label);
    if private { let _ = fs::write(format!("{}.private", fpath.display()), "private"); }
    let row = obj(vec![("ts", strftime_at("%Y-%m-%dT%H:%M:%S", ts).into()), ("file", name.into()), ("app", format!("android:{}", pkg).into()),
        ("title", title.into()), ("device", device.into()), ("private", private.into())]);
    use std::io::Write;
    let mut f = fs::OpenOptions::new().append(true).create(true).open(d.join("index.jsonl"))?;
    f.write_all(format!("{}\n", dumps(&row)).as_bytes())?;
    touch_device_live(device, vec![("package", pkg.into()), ("label", label.into()), ("title", title.into()), ("private", private.into())]);
    Ok(row)
}
