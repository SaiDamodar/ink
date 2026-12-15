//! Note storage: snapshots, bases, 3-way merge, put_note, tree, upload bodies, trash.
use crate::cfg::*;
use crate::pyjson::*;
use crate::util::*;
use serde_json::{Map, Value};
use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard, OnceLock};

pub const VERSION_EVERY: f64 = 600.0;
pub const VERSION_KEEP: usize = 40;
pub const BASE_KEEP: usize = 30;

/// Python's global `lock` + `dirty` (note json path -> last save time): the guard IS the lock.
pub type Dirty = HashMap<PathBuf, f64>;
pub fn lock() -> MutexGuard<'static, Dirty> {
    static L: OnceLock<Mutex<Dirty>> = OnceLock::new();
    L.get_or_init(|| Mutex::new(HashMap::new())).lock().unwrap_or_else(|e| e.into_inner())
}
pub fn failures() -> MutexGuard<'static, HashMap<PathBuf, i64>> {
    static L: OnceLock<Mutex<HashMap<PathBuf, i64>>> = OnceLock::new();
    L.get_or_init(|| Mutex::new(HashMap::new())).lock().unwrap_or_else(|e| e.into_inner())
}

pub fn snapshot(p: &Path) -> R<()> {
    if !p.exists() { return Ok(()); }
    keep_base(p)?;
    let d = with_suffix(p, ".versions");
    fs::create_dir_all(&d)?;
    let olds = glob_children(&d, ".json");
    if let Some(last) = olds.last() {
        if now() - mtime(last)? < VERSION_EVERY { return Ok(()); }
    }
    copy2(p, &d.join(format!("{}.json", strftime("%Y%m%d-%H%M%S"))))?;
    if olds.len() >= VERSION_KEEP {
        for f in &olds[..olds.len() - (VERSION_KEEP - 1)] { let _ = fs::remove_file(f); }
    }
    Ok(())
}

pub fn keep_base(p: &Path) -> R<()> {
    if !p.exists() { return Ok(()); }
    let d = with_suffix(p, ".bases");
    fs::create_dir_all(&d)?;
    let dst = d.join(format!("{}.json", mtime_ns(p)? / 1000));
    if !dst.exists() { copy2(p, &dst)?; }
    let mut olds: Vec<(i128, PathBuf)> = glob_children(&d, ".json").into_iter().filter_map(|f| stem(&f).parse::<i128>().ok().map(|n| (n, f))).collect();
    olds.sort();
    if olds.len() > BASE_KEEP {
        for (_, f) in &olds[..olds.len() - BASE_KEEP] { let _ = fs::remove_file(f); }
    }
    Ok(())
}

pub fn load_base(p: &Path, mt: f64) -> Option<Value> {
    let d = with_suffix(p, ".bases");
    let mut best: Option<(f64, PathBuf)> = None;
    for f in glob_children(&d, ".json") {
        let Ok(n) = stem(&f).parse::<i128>() else { continue };
        let diff = (n as f64 / 1e6 - mt).abs();
        if diff < 2e-3 && best.as_ref().map(|b| diff < b.0).unwrap_or(true) { best = Some((diff, f)); }
    }
    best.and_then(|(_, f)| read_json(&f).ok())
}

fn pyround2(x: f64) -> f64 { format!("{:.2}", x).parse().unwrap_or(x) }
fn n2(v: Option<&Value>) -> String {
    match v {
        Some(Value::Number(n)) => float_repr(pyround2(n.as_f64().unwrap_or(0.0))),
        other => pystr(other),
    }
}
pub fn stroke_id(st: &Value) -> String {
    use sha1::{Digest, Sha1};
    let empty = vec![Value::Array(vec![])];
    let pts = match st.get("pts") { Some(Value::Array(a)) if !a.is_empty() => a, _ => &empty };
    let pair = |p: &Value| -> String {
        let a = p.as_array().map(|a| a.as_slice()).unwrap_or(&[]);
        let items: Vec<String> = a.iter().take(2).map(|v| match v {
            Value::Number(_) => n2(Some(v)),
            Value::String(s) => py_repr(s),
            o => pystr(Some(o)),
        }).collect();
        format!("[{}]", items.join(", "))
    };
    let key = format!("{}|{}|{}|{}|{}", pystr(st.get("t")), n2(st.get("ts")), pair(&pts[0]), pair(pts.last().unwrap()), pts.len());
    let h = Sha1::digest(key.as_bytes());
    h.iter().map(|b| format!("{:02x}", b)).collect::<String>()[..16].to_string()
}

fn elem_id(e: &Value) -> String {
    match e.get("id") {
        Some(v) if truthy(v) => match v { Value::String(s) => s.clone(), o => format!("\0{}", dumps(o)) },
        _ => format!("\0{}", dumps_sorted(e)),
    }
}

type Ordered = (Vec<String>, HashMap<String, Value>);
fn by(items: Option<&Value>, keyf: &dyn Fn(&Value) -> String) -> Ordered {
    let mut order = vec![];
    let mut m = HashMap::new();
    if let Some(Value::Array(a)) = items {
        for i in a {
            let k = keyf(i);
            if !m.contains_key(&k) { order.push(k.clone()); m.insert(k, i.clone()); }
        }
    }
    (order, m)
}

pub fn merge_notes(base: Option<&Value>, server: &Value, client: &Value) -> Value {
    let empty = Value::Object(Map::new());
    let base = base.unwrap_or(&empty);
    let mut res: Map<String, Value> = client.as_object().cloned().unwrap_or_default();
    for name in ["strokes", "elements"] {
        let keyf: &dyn Fn(&Value) -> String = if name == "strokes" { &stroke_id } else { &elem_id };
        let (_, b) = by(base.get(name), keyf);
        let (so, s) = by(server.get(name), keyf);
        let (co, c) = by(client.get(name), keyf);
        let gone: HashSet<&String> = b.keys().filter(|k| !c.contains_key(*k) || !s.contains_key(*k)).collect();
        let mut out = vec![];
        let keys: Vec<&String> = so.iter().chain(co.iter().filter(|k| !s.contains_key(*k))).collect();
        for k in keys {
            if gone.contains(k) { continue; }
            let pick_c = c.contains_key(k) && (!s.contains_key(k) || (b.contains_key(k) && !py_eq(&c[k], &b[k])) || !b.contains_key(k));
            out.push(if pick_c { c[k].clone() } else { s[k].clone() });
        }
        res.insert(name.to_string(), Value::Array(out));
    }
    if let Some(so) = server.as_object() {
        for (k, v) in so {
            if k == "strokes" || k == "elements" { continue; }
            let in_client = client.get(k).is_some();
            if !in_client || (base.get(k).is_some() && py_eq(client.get(k).unwrap(), &base[k])) {
                res.insert(k.clone(), v.clone());
            }
        }
    }
    if server.get("pages").is_some() || client.get("pages").is_some() {
        let a = as_i(server.get("pages"), 1);
        let b = as_i(client.get("pages"), 1);
        res.insert("pages".into(), Value::from(a.max(b)));
    }
    Value::Object(res)
}

/// Returns (doc as stored, merged?)
pub fn put_note(p: &Path, doc: Value, base_mtime: Option<f64>) -> R<(Value, bool)> {
    let mut doc = doc;
    let mut merged = false;
    if let Some(bm) = base_mtime {
        if p.exists() && mtime(p)? > bm + 1e-3 {
            if let Ok(cur) = read_json(p) {
                doc = merge_notes(load_base(p, bm).as_ref(), &cur, &doc);
                merged = true;
            }
        }
    }
    if let Some(par) = p.parent() { fs::create_dir_all(par)?; }
    snapshot(p)?;
    write_atomic(p, dumps_compact(&doc).as_bytes(), ".json.tmp")?;
    Ok((doc, merged))
}

pub fn tree() -> Vec<Value> {
    let root = &cfg().root;
    let mut top = glob_children(root, ".json").into_iter().filter(|p| p.is_file()).collect::<Vec<_>>();
    sort_by_mtime_desc(&mut top);
    let nl = |v: &[PathBuf]| Value::Array(v.iter().map(|n| obj(vec![("name", Value::from(stem(n))), ("mtime", Value::from(mtime(n).unwrap_or(0.0)))])).collect());
    let mut out = vec![];
    if !top.is_empty() { out.push(obj(vec![("folder", "".into()), ("notes", nl(&top))])); }
    // every directory below root, sorted by path
    let mut dirs = vec![];
    let mut stack = vec![root.clone()];
    while let Some(d) = stack.pop() {
        if let Ok(rd) = fs::read_dir(&d) {
            for e in rd.flatten() {
                if e.file_type().map(|t| t.is_dir()).unwrap_or(false) { dirs.push(e.path()); stack.push(e.path()); }
            }
        }
    }
    dirs.sort();
    for f in dirs {
        let rel = rel_of(&f).to_string_lossy().into_owned();
        if rel.split('/').any(|part| part.starts_with('.') || [".assets", ".ai", ".versions", ".bases"].iter().any(|x| part.ends_with(x))) { continue; }
        let mut notes = glob_children(&f, ".json").into_iter().filter(|p| p.is_file()).collect::<Vec<_>>();
        sort_by_mtime_desc(&mut notes);
        out.push(obj(vec![("folder", rel.into()), ("notes", nl(&notes))]));
    }
    out
}

pub fn store_upload(kind: &str, q: &HashMap<String, String>, data: &[u8]) -> R<()> {
    let g = |k: &str| q.get(k).cloned().unwrap_or_default();
    let p = note_path(&g("f"), &g("n"))?;
    let dest;
    if kind == "pdf" {
        fs::create_dir_all(p.parent().unwrap())?;
        dest = with_suffix(&p, ".pdf");
    } else {
        let d = with_suffix(&p, ".assets");
        fs::create_dir_all(&d)?;
        dest = d.join(safe(&g("file"))?);
    }
    let tmp = with_name(&dest, &format!("{}.tmp", fname(&dest)));
    fs::write(&tmp, data)?;
    fs::rename(&tmp, &dest)?;
    lock().insert(p, now());
    Ok(())
}

pub fn upload_file(uid: &str) -> R<PathBuf> {
    if uid.is_empty() || uid.len() > 64 || !uid.chars().all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-') {
        return verr("bad upload id");
    }
    Ok(cfg().uploads.join(uid))
}
pub fn upload_received(uid: &str) -> R<u64> {
    let f = upload_file(uid)?;
    Ok(fs::metadata(&f).map(|m| m.len()).unwrap_or(0))
}

pub fn upload_max(kind: &str) -> Option<u64> { if kind == "pdf" || kind == "asset" { Some(200_000_000) } else { None } }

pub fn chunk_upload(q: &HashMap<String, String>, uid: &str, crange: &str, n: u64, read: &mut dyn FnMut(usize) -> R<Vec<u8>>) -> R<(u16, Value)> {
    use std::io::Write;
    static RX: OnceLock<regex::Regex> = OnceLock::new();
    let rx = RX.get_or_init(|| regex::Regex::new(r"^bytes (\d+)-(\d+)/(\d+)$").unwrap());
    let kind = q.get("kind").cloned().unwrap_or_default();
    let caps = rx.captures(crange.trim());
    let (caps, max) = match (caps, upload_max(&kind)) { (Some(c), Some(m)) => (c, m), _ => return verr("need Content-Range and kind=pdf|asset") };
    let a: u64 = caps[1].parse().unwrap_or(u64::MAX);
    let b: u64 = caps[2].parse().unwrap_or(0);
    let total: u64 = caps[3].parse().unwrap_or(u64::MAX);
    if total > max || b < a || b >= total || n != b - a + 1 || n > 8_000_000 { return verr("bad range"); }
    let f = upload_file(uid)?;
    fs::create_dir_all(&cfg().uploads)?;
    let mut have = fs::metadata(&f).map(|m| m.len()).unwrap_or(0);
    if a != have { return Ok((409, obj(vec![("error", "offset mismatch".into()), ("received", have.into())]))); }
    let body = read(n as usize)?;
    fs::OpenOptions::new().append(true).create(true).open(&f)?.write_all(&body)?;
    have += n;
    if have < total { return Ok((200, obj(vec![("ok", true.into()), ("received", have.into())]))); }
    let data = fs::read(&f)?;
    fs::remove_file(&f)?;
    store_upload(&kind, q, &data)?;
    Ok((200, obj(vec![("ok", true.into()), ("done", true.into()), ("received", have.into())])))
}

pub const NOTE_EXTS: [&str; 9] = [".json", ".png", ".md", ".pdf", ".assets", ".ai", ".versions", ".bases", ".ocrcache"];

pub fn move_note(b: &Value) -> R<()> {
    let old = note_path(&sget(b, "f"), &sget(b, "n"))?;
    let new = note_path(&sget(b, "to_f"), &sget(b, "to_n"))?;
    if !old.exists() { return verr("no such note"); }
    if new.exists() { return verr("target exists"); }
    fs::create_dir_all(new.parent().unwrap())?;
    for ext in NOTE_EXTS {
        let o = with_suffix(&old, ext);
        if o.exists() { fs::rename(&o, with_suffix(&new, ext))?; }
    }
    let mut g = lock();
    g.remove(&old);
    g.insert(new, 0.0);
    Ok(())
}

pub fn delete_note(b: &Value) -> R<()> {
    let p = note_path(&sget(b, "f"), &sget(b, "n"))?;
    let trash = cfg().root.join(".trash").join(strftime("%Y%m%d-%H%M%S"));
    fs::create_dir_all(&trash)?;
    for ext in NOTE_EXTS {
        let o = with_suffix(&p, ext);
        if o.exists() {
            let dst = trash.join(format!("{}__{}{}", folder_of(&p).replace('/', "__"), stem(&p), ext));
            if fs::rename(&o, &dst).is_err() { move_across(&o, &dst)?; }
        }
    }
    lock().remove(&p);
    Ok(())
}

pub fn move_across(src: &Path, dst: &Path) -> R<()> {
    if src.is_dir() {
        copy_tree(src, dst)?;
        fs::remove_dir_all(src)?;
    } else {
        fs::copy(src, dst)?;
        fs::remove_file(src)?;
    }
    Ok(())
}
pub fn copy_tree(src: &Path, dst: &Path) -> R<()> {
    fs::create_dir_all(dst)?;
    for e in fs::read_dir(src)?.flatten() {
        let t = dst.join(e.file_name());
        if e.file_type()?.is_dir() { copy_tree(&e.path(), &t)?; } else { fs::copy(e.path(), &t)?; }
    }
    Ok(())
}

pub fn restore(b: &Value) -> R<Value> {
    let tid = sget(b, "id");
    let (d, _, stm) = match tid.split_once('/') { Some((a, c)) => (a.to_string(), true, c.to_string()), None => (tid.clone(), false, String::new()) };
    let src = if !d.is_empty() { Some(cfg().root.join(".trash").join(safe(&d.replace(' ', ""))?)) } else { None };
    let src = match src { Some(s) if s.is_dir() => s, _ => return verr("no such trash entry") };
    let (folder, name) = match stm.rfind("__") { Some(i) => (stm[..i].to_string(), stm[i + 2..].to_string()), None => (String::new(), stm.clone()) };
    let folder = folder.replace("__", "/");
    let dest = note_path(&folder, &name)?;
    if dest.exists() { return verr("a note with that name exists"); }
    fs::create_dir_all(dest.parent().unwrap())?;
    let prefix = format!("{}.", stm);
    let mut files: Vec<PathBuf> = fs::read_dir(&src)?.flatten().map(|e| e.path()).filter(|p| fname(p).starts_with(&prefix) && fname(p).len() > prefix.len()).collect();
    files.sort();
    for f in files { fs::rename(&f, with_suffix(&dest, &suffix(&f)))?; }
    lock().insert(dest, 0.0);
    Ok(obj(vec![("ok", true.into()), ("f", folder.into()), ("n", name.into())]))
}

pub fn list_trash() -> Vec<Value> {
    let tr = cfg().root.join(".trash");
    let mut out = vec![];
    let mut ds: Vec<PathBuf> = fs::read_dir(&tr).map(|r| r.flatten().map(|e| e.path()).collect()).unwrap_or_default();
    ds.sort();
    ds.reverse();
    for d in ds {
        for js in glob_children(&d, ".json") {
            let s = stem(&js);
            let (folder, name) = match s.rfind("__") { Some(i) => (s[..i].to_string(), s[i + 2..].to_string()), None => (String::new(), s.clone()) };
            out.push(obj(vec![("id", format!("{}/{}", fname(&d), s).into()), ("f", folder.replace("__", "/").into()), ("n", name.into()), ("deleted", fname(&d).into())]));
        }
    }
    out.truncate(200);
    out
}
