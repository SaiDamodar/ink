//! Agent control surface: lets Claude drive the Ink app generically (see Ink app docs/AGENT_CONTROL.md).
//!   * command channel  GET  /api/agent/next?after=SEQ&wait=25   long-poll the app holds open while in the foreground
//!                      POST /api/agent/cmd   {op,...,wait}        queue a command for the app, wait for its ack
//!                      POST /api/agent/ack   {id,ok,message,data}  the app reports the result
//!                      GET  /api/agent/status                      is the app connected, recent acks
//!   * content ops      POST /api/agent/ops   {f,n,ops:[...]}       generic op engine on the note JSON (works with the app closed)
//!   * library ops      POST /api/agent/folder {op,name,...}        mkdir / rmdir(force -> trash) / rename / move
//!   * view             GET  /api/agent/render?f&n&page&rect=x0,y0,x1,y1&w=px   PNG crop of the rendered note
//! Coordinates are page units: x 0..1000, y 0..1414 per page; a note's pages are stacked, so document y = page*1414 + y.
//! Every op may carry `"page": N` (0-based) to make its y values page-relative.
use crate::bad;
use crate::cfg::*;
use crate::http::{Req, Resp};
use crate::pyjson::*;
use crate::store::*;
use crate::util::*;
use serde_json::{json, Map, Value};
use std::collections::HashMap;
use std::fs;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Condvar, Mutex, MutexGuard, OnceLock};
use std::time::{Duration, Instant};

// ================================================================ command channel
struct Q {
    seq: u64,
    cmds: Vec<(u64, f64, Value)>,
    acks: HashMap<String, Value>,
    ack_order: Vec<String>,
    last_poll: f64,
}
fn qs() -> &'static (Mutex<Q>, Condvar) {
    static S: OnceLock<(Mutex<Q>, Condvar)> = OnceLock::new();
    // seq starts at the wall clock (ms) so it stays monotonic across server restarts
    S.get_or_init(|| (Mutex::new(Q { seq: (now() * 1000.0) as u64, cmds: vec![], acks: HashMap::new(), ack_order: vec![], last_poll: 0.0 }), Condvar::new()))
}
fn qlock() -> MutexGuard<'static, Q> { qs().0.lock().unwrap_or_else(|e| e.into_inner()) }

/// The app long-polls (re-armed at least every 5 s while it waits); "connected" = polled within the last 12 s.
pub fn connected() -> bool { now() - qlock().last_poll < 12.0 }

pub fn enqueue(cmd: Value) -> String {
    let mut g = qlock();
    g.seq += 1;
    let seq = g.seq;
    let id = format!("c{}", seq);
    let mut c = cmd;
    if let Some(o) = c.as_object_mut() {
        o.insert("id".into(), id.clone().into());
        o.insert("seq".into(), seq.into());
        o.insert("at".into(), now().into());
    }
    let t = now();
    g.cmds.retain(|x| t - x.1 < 120.0); // a command older than 2 minutes is stale: the app was away
    g.cmds.push((seq, t, c));
    let l = g.cmds.len();
    if l > 50 { g.cmds.drain(..l - 50); }
    drop(g);
    qs().1.notify_all();
    id
}

/// Old `ink open` / `sync` queue (api/command): mirror into the agent queue. True = a new-build app is listening,
/// so the legacy file queue is skipped (old builds poll it; new ones never would drain it).
pub fn legacy_command(b: &Value) -> bool {
    let live = connected();
    let t = b.get("type").and_then(|t| t.as_str()).unwrap_or("");
    let mut c = b.as_object().cloned().unwrap_or_default();
    c.remove("type");
    c.insert("op".into(), t.into());
    enqueue(Value::Object(c));
    live
}

fn next(after: u64, wait: f64) -> Value {
    let deadline = Instant::now() + Duration::from_secs_f64(wait.clamp(0.0, 30.0));
    let mut g = qlock();
    g.last_poll = now();
    loop {
        let items: Vec<Value> = g.cmds.iter().filter(|c| c.0 > after).map(|c| c.2.clone()).collect();
        let rem = deadline.saturating_duration_since(Instant::now());
        if !items.is_empty() || rem.is_zero() {
            g.last_poll = now();
            return json!({"seq": g.seq, "cmds": items});
        }
        let (ng, _) = qs().1.wait_timeout(g, rem.min(Duration::from_secs(5))).unwrap_or_else(|e| e.into_inner());
        g = ng;
        g.last_poll = now();
    }
}

fn wait_ack(id: &str, wait: f64) -> Option<Value> {
    let deadline = Instant::now() + Duration::from_secs_f64(wait.clamp(0.0, 60.0));
    let mut g = qlock();
    loop {
        if let Some(a) = g.acks.get(id) { return Some(a.clone()); }
        let rem = deadline.saturating_duration_since(Instant::now());
        if rem.is_zero() { return None; }
        let (ng, _) = qs().1.wait_timeout(g, rem).unwrap_or_else(|e| e.into_inner());
        g = ng;
    }
}

fn post_cmd(b: &Value) -> R<Value> {
    let mut cmd = b.get("cmd").cloned().unwrap_or_else(|| b.clone());
    let wait = b.get("wait").and_then(|w| w.as_f64()).unwrap_or(10.0);
    if let Some(o) = cmd.as_object_mut() { o.remove("wait"); }
    if cmd.get("op").and_then(|o| o.as_str()).unwrap_or("").is_empty() { bad!("command needs an \"op\""); }
    let id = enqueue(cmd);
    if wait <= 0.0 { return Ok(json!({"ok": true, "id": id, "queued": true, "connected": connected()})); }
    match wait_ack(&id, wait) {
        Some(a) => Ok(json!({"ok": a.get("ok").and_then(|x| x.as_bool()).unwrap_or(false), "id": id, "ack": a, "connected": true})),
        None => Ok(json!({"ok": false, "id": id, "connected": connected(),
            "error": format!("no ack from the app within {}s ({}); it stays queued for 2 minutes", wait, if connected() { "app is connected but didn't answer: old build or busy" } else { "app not connected: closed, in the background, or an old build" })})),
    }
}

fn post_ack(b: &Value) -> R<Value> {
    let id = sget(b, "id");
    if id.is_empty() { bad!("ack needs id"); }
    let mut a = b.as_object().cloned().unwrap_or_default();
    a.insert("acked_at".into(), now().into());
    let mut g = qlock();
    g.acks.insert(id.clone(), Value::Object(a));
    g.ack_order.push(id);
    while g.ack_order.len() > 200 { let old = g.ack_order.remove(0); g.acks.remove(&old); }
    drop(g);
    qs().1.notify_all();
    Ok(json!({"ok": true}))
}

fn status() -> Value {
    let g = qlock();
    let recent: Vec<Value> = g.ack_order.iter().rev().take(8).filter_map(|i| g.acks.get(i).cloned()).collect();
    json!({"connected": now() - g.last_poll < 12.0, "last_poll_age_s": if g.last_poll > 0.0 { Value::from((now() - g.last_poll).round()) } else { Value::Null },
        "queued": g.cmds.len(), "recent_acks": recent})
}

// ================================================================ routes
pub fn get(req: &Req) -> R<Resp> {
    match req.path.as_str() {
        "/api/agent/next" => {
            let after = req.q("after").trim().parse::<u64>().unwrap_or(0);
            let wait = req.q("wait").trim().parse::<f64>().unwrap_or(25.0);
            Ok(Resp::Json(200, next(after, wait)))
        }
        "/api/agent/status" => Ok(Resp::Json(200, status())),
        "/api/agent/render" => render_crop(req),
        _ => Ok(Resp::Json(404, obj(vec![("error", "not found".into())]))),
    }
}

pub fn post(path: &str, b: Value) -> R<Resp> {
    let v = match path {
        "/api/agent/cmd" => post_cmd(&b)?,
        "/api/agent/ack" => post_ack(&b)?,
        "/api/agent/ops" => {
            let ops: Vec<Value> = match b.get("ops") { Some(Value::Array(a)) => a.clone(), _ => match b.get("op") { Some(_) => vec![b.clone()], None => bad!("ops must be a list") } };
            apply_to_note(&sget(&b, "f"), &sget(&b, "n"), &ops, b.get("dry_run").and_then(|d| d.as_bool()).unwrap_or(false))?
        }
        "/api/agent/folder" => folder_op(&b)?,
        _ => return Ok(Resp::Json(404, obj(vec![("error", "not found".into())]))),
    };
    Ok(Resp::Json(200, v))
}

// ================================================================ render crop
fn render_crop(req: &Req) -> R<Resp> {
    let p = note_path(&req.q("f"), &req.q("n"))?;
    if !p.exists() { return Ok(Resp::Json(404, obj(vec![("error", "no such note".into())]))); }
    let doc = read_json(&p)?;
    let pages = as_i(doc.get("pages"), 1).max(1);
    let pm = crate::render::render_pixmap(&doc, Some(&with_suffix(&p, ".pdf")), Some(&with_suffix(&p, ".assets")))?;
    let s = crate::render::render_scale(pages);
    let im = crate::render::to_rgb(&pm);
    drop(pm);
    let page = req.q("page").trim().parse::<i64>().ok();
    let rect: Vec<f64> = req.q("rect").split(',').filter_map(|x| x.trim().parse().ok()).collect();
    let (mut x0, mut y0, mut x1, mut y1) = (0.0, 0.0, PAGE_W, PAGE_H * pages as f64);
    if let Some(pg) = page {
        let pg = pg.clamp(0, pages - 1) as f64;
        (y0, y1) = (pg * PAGE_H, (pg + 1.0) * PAGE_H);
        if rect.len() == 4 { (x0, y0, x1, y1) = (rect[0], pg * PAGE_H + rect[1], rect[2], pg * PAGE_H + rect[3]); }
    } else if rect.len() == 4 { (x0, y0, x1, y1) = (rect[0], rect[1], rect[2], rect[3]); }
    let (w_img, h_img) = (im.width() as f64, im.height() as f64);
    let px0 = (x0.min(x1) * s).clamp(0.0, w_img - 2.0);
    let py0 = (y0.min(y1) * s).clamp(0.0, h_img - 2.0);
    let px1 = (x0.max(x1) * s).clamp(px0 + 1.0, w_img);
    let py1 = (y0.max(y1) * s).clamp(py0 + 1.0, h_img);
    let crop = image::imageops::crop_imm(&im, px0 as u32, py0 as u32, (px1 - px0) as u32, (py1 - py0) as u32).to_image();
    let want = req.q("w").trim().parse::<f64>().unwrap_or(if rect.len() == 4 { ((x1 - x0) * 2.0).clamp(400.0, 1400.0) } else { 800.0 }).clamp(100.0, 2400.0);
    let out = if (crop.width() as f64 - want).abs() > 2.0 {
        let hh = ((crop.height() as f64) * want / crop.width() as f64).max(1.0) as u32;
        image::imageops::resize(&crop, want as u32, hh, image::imageops::FilterType::Triangle)
    } else { crop };
    let mut buf = vec![];
    image::DynamicImage::ImageRgb8(out).write_to(&mut std::io::Cursor::new(&mut buf), image::ImageFormat::Png).map_err(|e| Err::X(e.to_string()))?;
    Ok(Resp::Bytes(200, buf, "image/png".into()))
}

// ================================================================ library ops
fn count_notes(d: &std::path::Path) -> (usize, usize) {
    let (mut notes, mut dirs) = (0, 0);
    if let Ok(rd) = fs::read_dir(d) {
        for e in rd.flatten() {
            let n = e.file_name().to_string_lossy().into_owned();
            let p = e.path();
            if p.is_dir() {
                if n.ends_with(".assets") || n.ends_with(".ai") || n.ends_with(".versions") || n.ends_with(".bases") || n.starts_with('.') { continue; }
                dirs += 1;
                let (a, b) = count_notes(&p);
                notes += a; dirs += b;
            } else if n.ends_with(".json") { notes += 1; }
        }
    }
    (notes, dirs)
}

fn trash_dir_notes(d: &std::path::Path, trashed: &mut Vec<String>) -> R<()> {
    for js in rglob_ext(d, ".json") {
        let rel = rel_of(&js);
        if rel.components().any(|c| { let s = c.as_os_str().to_string_lossy(); s.ends_with(".versions") || s.ends_with(".bases") || s.ends_with(".assets") || s.ends_with(".ai") }) { continue; }
        let b = json!({"f": folder_of(&js), "n": stem(&js)});
        delete_note(&b)?;
        trashed.push(format!("{}/{}", folder_of(&js), stem(&js)));
    }
    Ok(())
}

fn folder_op(b: &Value) -> R<Value> {
    let c = cfg();
    let op = sget(b, "op");
    let name = sget(b, "name");
    match op.as_str() {
        "mkdir" => { fs::create_dir_all(c.root.join(safe_folder(&name)?))?; Ok(json!({"ok": true, "folder": name})) }
        "rmdir" => {
            let d = c.root.join(safe_folder(&name)?);
            if !d.is_dir() { return Ok(json!({"ok": true, "note": "no such folder (already gone)"})); }
            let (notes, subs) = count_notes(&d);
            let force = b.get("force").and_then(|f| f.as_bool()).unwrap_or(false);
            if (notes > 0 || subs > 0) && !force {
                bad!("folder {} not empty ({} notes, {} subfolders); pass force:true to move the notes to .trash (restorable with `ink restore`)", name, notes, subs);
            }
            let mut trashed = vec![];
            trash_dir_notes(&d, &mut trashed)?;
            fs::remove_dir_all(&d)?;
            Ok(json!({"ok": true, "trashed": trashed}))
        }
        "rename" | "move" => {
            let to = sget(b, "to");
            let (from_d, to_d) = (c.root.join(safe_folder(&name)?), c.root.join(safe_folder(&to)?));
            if !from_d.is_dir() { bad!("no such folder {}", name); }
            if to_d.exists() { bad!("target {} exists", to); }
            if to.starts_with(&format!("{}/", name)) { bad!("can't move a folder into itself"); }
            if let Some(par) = to_d.parent() { fs::create_dir_all(par)?; }
            fs::rename(&from_d, &to_d)?;
            let mut g = lock();
            for js in rglob_ext(&to_d, ".json") { g.insert(js, 0.0); }
            Ok(json!({"ok": true, "from": name, "to": to}))
        }
        "ls" => Ok(json!({"ok": true, "tree": tree()})),
        _ => bad!("unknown folder op {:?} (mkdir | rmdir | rename | move | ls)", op),
    }
}

// ================================================================ content op engine
static IDC: AtomicU64 = AtomicU64::new(0);
fn new_id() -> String { format!("a{}{}", radix36((now() * 1000.0) as u64), IDC.fetch_add(1, Ordering::Relaxed) % 1296) }
fn radix36(mut n: u64) -> String {
    if n == 0 { return "0".into(); }
    let mut s = vec![];
    while n > 0 { s.push(b"0123456789abcdefghijklmnopqrstuvwxyz"[(n % 36) as usize]); n /= 36; }
    s.reverse();
    String::from_utf8(s).unwrap()
}

fn gf(v: &Value, k: &str) -> Option<f64> {
    match v.get(k) { Some(Value::Number(n)) => n.as_f64(), Some(Value::String(s)) => s.trim().parse().ok(), _ => None }
}
fn gs<'a>(v: &'a Value, k: &str) -> Option<&'a str> { v.get(k).and_then(|x| x.as_str()) }
fn gb(v: &Value, k: &str) -> Option<bool> { v.get(k).and_then(|x| x.as_bool()) }
fn r1(x: f64) -> f64 { (x * 10.0).round() / 10.0 }
fn off_y(op: &Value) -> f64 { gf(op, "page").unwrap_or(0.0).max(0.0).floor() * PAGE_H }
fn arr<'a>(doc: &'a mut Value, k: &str) -> &'a mut Vec<Value> {
    let o = doc.as_object_mut().expect("note object");
    let e = o.entry(k.to_string()).or_insert_with(|| Value::Array(vec![]));
    if !e.is_array() { *e = Value::Array(vec![]); }
    e.as_array_mut().unwrap()
}
#[cfg(test)]
fn alen(doc: &Value, k: &str) -> usize { doc.get(k).and_then(|a| a.as_array()).map(|a| a.len()).unwrap_or(0) }
fn colour(op: &Value, k: &str, d: &str) -> String {
    let c = gs(op, k).or_else(|| gs(op, "colour")).or_else(|| gs(op, "color")).unwrap_or(d);
    named_colour(c)
}
fn named_colour(c: &str) -> String {
    let t = c.trim().to_lowercase();
    let hex = match t.as_str() {
        "red" => "#ff4d4d", "green" => "#5ece3c", "blue" => "#4d9fff", "yellow" => "#f6ca45", "orange" => "#ff9f40", "purple" => "#b57bff",
        "pink" => "#ff7eb6", "white" => "#f2f2f2", "black" => "#000000", "grey" | "gray" => "#9a9a9a", "cyan" => "#40d9e6", "brown" => "#a9743f",
        _ => return if t.starts_with('#') || t.is_empty() { c.trim().to_string() } else { format!("#{}", t) },
    };
    hex.to_string()
}

type Pt = (f64, f64);
fn parse_pts(v: Option<&Value>, oy: f64) -> R<Vec<Pt>> {
    let mut out = vec![];
    match v {
        Some(Value::String(s)) => {
            for tok in s.split_whitespace() {
                let mut it = tok.split(',').filter_map(|x| x.parse::<f64>().ok());
                match (it.next(), it.next()) { (Some(x), Some(y)) => out.push((x, y + oy)), _ => bad!("bad point {:?} (want x,y)", tok) }
            }
        }
        Some(Value::Array(a)) => {
            for p in a {
                match p {
                    Value::Array(c) if c.len() >= 2 => out.push((c[0].as_f64().unwrap_or(0.0), c[1].as_f64().unwrap_or(0.0) + oy)),
                    Value::Object(_) => out.push((gf(p, "x").unwrap_or(0.0), gf(p, "y").unwrap_or(0.0) + oy)),
                    _ => bad!("bad point {} (want [x,y])", dumps(p)),
                }
            }
        }
        _ => bad!("pts required"),
    }
    if out.is_empty() { bad!("pts is empty"); }
    Ok(out)
}

/// Evenly spaced points (like the CLI: every ~step units) so it renders like pen ink.
fn densify(pts: &[Pt], step: f64) -> Vec<Value> {
    let mut out = vec![];
    for w in pts.windows(2) {
        let (a, b) = (w[0], w[1]);
        let k = ((b.0 - a.0).hypot(b.1 - a.1) / step).floor().max(1.0) as usize;
        for i in 0..k { out.push(json!([r1(a.0 + (b.0 - a.0) * i as f64 / k as f64), r1(a.1 + (b.1 - a.1) * i as f64 / k as f64), 0.5])); }
    }
    let l = pts[pts.len() - 1];
    out.push(json!([r1(l.0), r1(l.1), 0.5]));
    if out.len() == 1 { out.push(out[0].clone()); }
    out
}
fn make_stroke(pts: &[Pt], t: &str, c: &str, w: f64, step: f64, ls: Option<&str>) -> Value {
    let mut st = Map::new();
    st.insert("t".into(), t.into());
    st.insert("c".into(), c.into());
    st.insert("w".into(), w.into());
    if t != "hl" { st.insert("pk".into(), "ball".into()); }
    st.insert("pts".into(), Value::Array(densify(pts, step)));
    if let Some(l) = ls { st.insert("ls".into(), l.into()); }
    Value::Object(st)
}

fn stroke_bb(st: &Value) -> Option<[f64; 4]> {
    let pts = st.get("pts")?.as_array()?;
    let mut bb = [f64::MAX, f64::MAX, f64::MIN, f64::MIN];
    for p in pts {
        let (x, y) = (p.get(0)?.as_f64()?, p.get(1)?.as_f64()?);
        bb = [bb[0].min(x), bb[1].min(y), bb[2].max(x), bb[3].max(y)];
    }
    if bb[0] > bb[2] { return None; }
    let h = fnum(st.get("w"), 2.0) / 2.0;
    Some([bb[0] - h, bb[1] - h, bb[2] + h, bb[3] + h])
}
fn el_bb(e: &Value) -> [f64; 4] {
    let (x, y) = (fnum(e.get("x"), 0.0), fnum(e.get("y"), 0.0));
    [x, y, x + fnum(e.get("w"), 0.0), y + fnum(e.get("h"), 0.0)]
}
fn el_type(e: &Value) -> &str { e.get("type").and_then(|t| t.as_str()).unwrap_or("") }

fn est_lines(text: &str, size: f64, w: f64) -> usize {
    let per = (((w - 16.0) / (size * 0.55)).floor() as usize).max(1);
    text.split('\n').map(|l| ((l.chars().count() + per - 1) / per).max(1)).sum::<usize>().max(1)
}
fn est_h(text: &str, size: f64, w: f64) -> f64 { (est_lines(text, size, w) as f64 * size * 1.4 + 10.0).round() }

// ---------------------------------------------------------------- targets / regions
#[derive(Default)]
struct Sel { st: Vec<usize>, el: Vec<usize> }

fn rect_of(v: &Value, oy: f64) -> Option<[f64; 4]> {
    let a = v.as_array()?;
    if a.len() != 4 { return None; }
    let n: Vec<f64> = a.iter().map(|x| x.as_f64().unwrap_or(0.0)).collect();
    Some([n[0].min(n[2]), n[1].min(n[3]) + oy, n[0].max(n[2]), n[1].max(n[3]) + oy])
}

/// Rects for a `match` string: text-bearing elements containing it, and OCR lines (page-relative boxes) containing it.
fn match_rects(doc: &Value, needle: &str) -> Vec<[f64; 4]> {
    let nd = needle.to_lowercase();
    let mut out = vec![];
    for e in doc.get("elements").and_then(|e| e.as_array()).map(|a| a.as_slice()).unwrap_or(&[]) {
        if matches!(el_type(e), "text" | "sticky") && gs(e, "text").unwrap_or("").to_lowercase().contains(&nd) { out.push(el_bb(e)); }
    }
    for o in doc.get("ocr").and_then(|e| e.as_array()).map(|a| a.as_slice()).unwrap_or(&[]) {
        if gs(o, "text").unwrap_or("").to_lowercase().contains(&nd) {
            if let Some(b) = o.get("box").and_then(|b| b.as_array()) {
                let n: Vec<f64> = b.iter().map(|x| x.as_f64().unwrap_or(0.0)).collect();
                if n.len() == 4 { let oy = fnum(o.get("page"), 0.0) * PAGE_H; out.push([n[0], n[1] + oy, n[2], n[3] + oy]); }
            }
        }
    }
    out.truncate(40);
    out
}

/// The `region` of an op (or the op itself): {rect|rects|match, page, mode: center|inside|touch, types, ids}.
fn region_rects(doc: &Value, r: &Value) -> R<Vec<[f64; 4]>> {
    let oy = off_y(r);
    let mut rects = vec![];
    if let Some(x) = r.get("rect").and_then(|x| rect_of(x, oy)) { rects.push(x); }
    if let Some(Value::Array(a)) = r.get("rects") { for x in a { if let Some(x) = rect_of(x, oy) { rects.push(x); } } }
    if let Some(m) = gs(r, "match") { rects.extend(match_rects(doc, m)); if rects.is_empty() { bad!("nothing matches {:?} (check ink_inspect / render the page)", m); } }
    Ok(rects)
}

fn select(doc: &Value, op: &Value) -> R<(Sel, Vec<[f64; 4]>)> {
    let r = op.get("region").filter(|x| x.is_object()).unwrap_or(op);
    let rects = region_rects(doc, r)?;
    let ids: Vec<String> = match r.get("ids") { Some(Value::Array(a)) => a.iter().filter_map(|x| x.as_str().map(String::from)).collect(), _ => vec![] };
    if rects.is_empty() && ids.is_empty() { bad!("a region needs rect:[x0,y0,x1,y1] (page units, + page) | rects | match | ids"); }
    let mode = gs(r, "mode").unwrap_or(if gs(r, "match").is_some() { "touch" } else { "center" });
    let types: Option<Vec<String>> = match r.get("types") { Some(Value::Array(a)) => Some(a.iter().filter_map(|x| x.as_str().map(|s| s.to_lowercase())).collect()), Some(Value::String(s)) => Some(vec![s.to_lowercase()]), _ => None };
    let ok_t = |kind: &str, generic: &str| types.as_ref().map(|t| t.iter().any(|x| x == kind || x == generic || x == "all")).unwrap_or(true);
    let hit = |bb: [f64; 4]| rects.iter().any(|q| match mode {
        "inside" => bb[0] >= q[0] && bb[1] >= q[1] && bb[2] <= q[2] && bb[3] <= q[3],
        "touch" => bb[0] <= q[2] && bb[2] >= q[0] && bb[1] <= q[3] && bb[3] >= q[1],
        _ => { let (cx, cy) = ((bb[0] + bb[2]) / 2.0, (bb[1] + bb[3]) / 2.0); cx >= q[0] && cx <= q[2] && cy >= q[1] && cy <= q[3] }
    });
    let mut sel = Sel::default();
    for (i, st) in doc.get("strokes").and_then(|s| s.as_array()).map(|a| a.as_slice()).unwrap_or(&[]).iter().enumerate() {
        let kind = if gs(st, "t") == Some("hl") { "hl" } else { "pen" };
        if ok_t(kind, "stroke") && ok_t(kind, "strokes") { if let Some(bb) = stroke_bb(st) { if !rects.is_empty() && hit(bb) { sel.st.push(i); } } }
    }
    for (i, e) in doc.get("elements").and_then(|s| s.as_array()).map(|a| a.as_slice()).unwrap_or(&[]).iter().enumerate() {
        let by_id = gs(e, "id").map(|id| ids.iter().any(|x| x == id)).unwrap_or(false);
        if by_id || (!rects.is_empty() && ok_t(el_type(e), "element") && hit(el_bb(e))) { sel.el.push(i); }
    }
    Ok((sel, rects))
}

fn shift_pts_world(v: &mut Value, dx: f64, dy: f64) {
    if let Some(a) = v.as_array_mut() { for p in a { if let Some(c) = p.as_array_mut() { if c.len() >= 2 { c[0] = r1(c[0].as_f64().unwrap_or(0.0) + dx).into(); c[1] = r1(c[1].as_f64().unwrap_or(0.0) + dy).into(); } } } }
}
fn move_el(e: &mut Value, dx: f64, dy: f64) {
    let o = e.as_object_mut().unwrap();
    for (k, d) in [("x", dx), ("y", dy)] { let n = o.get(k).and_then(|v| v.as_f64()).unwrap_or(0.0); o.insert(k.into(), r1(n + d).into()); }
    if o.get("type").and_then(|t| t.as_str()) == Some("connector") {
        if let Some(p) = o.get_mut("pts") { shift_pts_world(p, dx, dy); }
        for k in ["cfrom", "cto"] {
            if let Some(c) = o.get_mut(k).and_then(|c| c.as_object_mut()) {
                if c.contains_key("x") && c.contains_key("y") {
                    let (x, y) = (c["x"].as_f64().unwrap_or(0.0), c["y"].as_f64().unwrap_or(0.0));
                    c.insert("x".into(), r1(x + dx).into()); c.insert("y".into(), r1(y + dy).into());
                }
            }
        }
    }
}
fn move_stroke(st: &mut Value, dx: f64, dy: f64) { if let Some(p) = st.get_mut("pts") { shift_pts_world(p, dx, dy); } }

fn new_el_id_for(e: &mut Value) { e.as_object_mut().unwrap().insert("id".into(), new_id().into()); }

// ---------------------------------------------------------------- ops
fn is_readonly(name: &str) -> bool { matches!(name, "inspect" | "find") }

pub fn apply_ops(doc: &mut Value, ops: &[Value]) -> R<Vec<Value>> {
    if !doc.is_object() { bad!("note is not an object"); }
    let mut out = vec![];
    for (i, op) in ops.iter().enumerate() {
        let name = gs(op, "op").unwrap_or("").to_string();
        match apply_one(doc, &name, op) {
            Ok(v) => out.push(v),
            Err(Err::V(m)) => return Err(Err::V(format!("op {} ({}): {}", i, name, m))),
            Err(e) => return Err(e),
        }
    }
    Ok(out)
}

fn apply_one(doc: &mut Value, name: &str, op: &Value) -> R<Value> {
    match name {
        "stroke" | "draw" => op_stroke(doc, op),
        "shape" => op_shape(doc, op, gs(op, "kind").unwrap_or("rect")),
        "line" | "rect" | "ellipse" | "circle" | "arrow" | "polyline" | "polygon" => op_shape(doc, op, name),
        "highlight" => op_highlight(doc, op),
        "text" | "write" => op_text(doc, op),
        "region.move" | "move" => region_move(doc, op),
        "region.scale" | "scale" => region_scale(doc, op),
        "region.delete" | "delete" => region_delete(doc, op),
        "region.font" | "font" => region_font(doc, op),
        "region.recolor" | "recolor" => region_recolor(doc, op),
        "region.copy" | "copy" => region_copy(doc, op),
        "region.set" | "element.set" => region_set(doc, op),
        "element.delete" => region_delete(doc, op),
        "page.add" | "page.delete" | "page.move" | "page.duplicate" => page_remap(doc, name, op),
        "page.clear" | "clear" => page_clear(doc, op),
        "page.template" | "template" | "paper" => page_template(doc, op),
        "note.set" => note_set(doc, op),
        "json.set" => json_set(doc, op),
        "find" => op_find(doc, op),
        "inspect" => op_inspect(doc, op),
        "" => bad!("op needs an \"op\" name"),
        _ => bad!("unknown op {:?}. Content ops: stroke shape line rect ellipse circle arrow polyline polygon highlight text region.move region.scale region.delete region.font region.recolor region.copy region.set page.add page.delete page.move page.duplicate page.clear page.template note.set json.set find inspect", name),
    }
}

fn op_stroke(doc: &mut Value, op: &Value) -> R<Value> {
    let pts = parse_pts(op.get("pts").or_else(|| op.get("points")), off_y(op))?;
    let hl = gs(op, "t") == Some("hl") || gs(op, "kind") == Some("hl") || gb(op, "highlighter") == Some(true);
    let st = make_stroke(&pts, if hl { "hl" } else { "pen" }, &colour(op, "c", if hl { "#f6ca45" } else { "#f2f2f2" }), gf(op, "width").or_else(|| gf(op, "w")).unwrap_or(if hl { 20.0 } else { 3.0 }), gf(op, "step").unwrap_or(3.0), gs(op, "ls"));
    arr(doc, "strokes").push(st);
    Ok(json!({"ok": true, "strokes": 1, "points": pts.len()}))
}

fn ellipse_pts(x: f64, y: f64, w: f64, h: f64) -> Vec<Pt> {
    (0..=72).map(|i| { let a = i as f64 / 72.0 * std::f64::consts::TAU; (x + w / 2.0 + w / 2.0 * a.cos(), y + h / 2.0 + h / 2.0 * a.sin()) }).collect()
}
fn arrow_pts(a: Pt, b: Pt) -> Vec<Pt> {
    let len = (b.0 - a.0).hypot(b.1 - a.1);
    let head = (len * 0.22).clamp(14.0, 60.0);
    let ang = (a.1 - b.1).atan2(a.0 - b.0);
    let wing = |d: f64| (b.0 + head * (ang + d).cos(), b.1 + head * (ang + d).sin());
    vec![a, b, wing(0.45), b, wing(-0.45)]
}

fn op_shape(doc: &mut Value, op: &Value, kind: &str) -> R<Value> {
    let oy = off_y(op);
    let as_obj = matches!(gs(op, "as"), Some("object") | Some("element")) ;
    let c = colour(op, "c", "#f2f2f2");
    let w = gf(op, "width").or_else(|| gf(op, "lw")).unwrap_or(3.0);
    // geometry: box (rect/ellipse/circle) or endpoints (line/arrow) or point list (polyline/polygon)
    let mut bx: Option<[f64; 4]> = None; // x,y,w,h
    if let Some(r) = op.get("rect").and_then(|x| rect_of(x, oy)) { bx = Some([r[0], r[1], r[2] - r[0], r[3] - r[1]]); }
    else if let (Some(x), Some(y), Some(ww), Some(hh)) = (gf(op, "x"), gf(op, "y"), gf(op, "w"), gf(op, "h")) { bx = Some([x, y + oy, ww, hh]); }
    else if let (Some(cx), Some(cy)) = (gf(op, "cx"), gf(op, "cy")) {
        let (rx, ry) = (gf(op, "rx").or_else(|| gf(op, "r")).unwrap_or(40.0), gf(op, "ry").or_else(|| gf(op, "r")).unwrap_or(40.0));
        bx = Some([cx - rx, cy + oy - ry, rx * 2.0, ry * 2.0]);
    }
    let ends = if let (Some(x1), Some(y1), Some(x2), Some(y2)) = (gf(op, "x1"), gf(op, "y1"), gf(op, "x2"), gf(op, "y2")) { Some(((x1, y1 + oy), (x2, y2 + oy))) }
        else if let (Some(f), Some(t)) = (op.get("from"), op.get("to")) { let p = parse_pts(Some(&json!([f, t])), oy)?; Some((p[0], p[1])) } else { None };
    let fill = gs(op, "fill").map(named_colour);
    let kind = if kind == "circle" { "ellipse" } else { kind };
    if as_obj {
        let mut e = Map::new();
        e.insert("id".into(), new_id().into());
        e.insert("type".into(), "shape".into());
        e.insert("c".into(), c.clone().into());
        e.insert("size".into(), w.into());
        e.insert("text".into(), "".into());
        if let Some(f) = &fill { e.insert("bg".into(), f.clone().into()); }
        if let Some(l) = gs(op, "ls") { e.insert("lt".into(), l.into()); }
        match kind {
            "rect" | "ellipse" => {
                let b = bx.ok_or_else(|| Err::V("rect/ellipse need rect:[x0,y0,x1,y1] | x,y,w,h | cx,cy,r".into()))?;
                for (k, v) in [("x", b[0]), ("y", b[1]), ("w", b[2]), ("h", b[3])] { e.insert(k.into(), r1(v).into()); }
                e.insert("kind".into(), kind.into());
            }
            "line" | "arrow" => {
                let (a, b) = ends.ok_or_else(|| Err::V("line/arrow need x1,y1,x2,y2 (or from,to)".into()))?;
                let (x0, y0, x1, y1) = (a.0.min(b.0), a.1.min(b.1), a.0.max(b.0), a.1.max(b.1));
                let (ww, hh) = ((x1 - x0).max(1.0), (y1 - y0).max(1.0));
                for (k, v) in [("x", x0), ("y", y0), ("w", ww), ("h", hh)] { e.insert(k.into(), r1(v).into()); }
                e.insert("kind".into(), kind.into());
                e.insert("pts".into(), json!([[(a.0 - x0) / ww, (a.1 - y0) / hh], [(b.0 - x0) / ww, (b.1 - y0) / hh]]));
                if kind == "arrow" { e.insert("heads".into(), "end".into()); }
            }
            "polygon" | "polyline" => {
                let p = parse_pts(op.get("pts"), oy)?;
                let (x0, y0) = (p.iter().map(|q| q.0).fold(f64::MAX, f64::min), p.iter().map(|q| q.1).fold(f64::MAX, f64::min));
                let (x1, y1) = (p.iter().map(|q| q.0).fold(f64::MIN, f64::max), p.iter().map(|q| q.1).fold(f64::MIN, f64::max));
                let (ww, hh) = ((x1 - x0).max(1.0), (y1 - y0).max(1.0));
                for (k, v) in [("x", x0), ("y", y0), ("w", ww), ("h", hh)] { e.insert(k.into(), r1(v).into()); }
                e.insert("kind".into(), if p.len() == 3 && kind == "polygon" { "tri" } else { "poly" }.into());
                e.insert("pts".into(), Value::Array(p.iter().map(|q| json!([(q.0 - x0) / ww, (q.1 - y0) / hh])).collect()));
            }
            _ => bad!("unknown shape kind {:?}", kind),
        }
        let id = e["id"].clone();
        arr(doc, "elements").push(Value::Object(e));
        return Ok(json!({"ok": true, "elements": 1, "id": id}));
    }
    // ink mode: strokes
    let mut polys: Vec<Vec<Pt>> = vec![];
    match kind {
        "rect" => { let b = bx.ok_or_else(|| Err::V("rect needs rect:[x0,y0,x1,y1] | x,y,w,h".into()))?; polys.push(vec![(b[0], b[1]), (b[0] + b[2], b[1]), (b[0] + b[2], b[1] + b[3]), (b[0], b[1] + b[3]), (b[0], b[1])]); }
        "ellipse" => { let b = bx.ok_or_else(|| Err::V("ellipse needs rect | cx,cy,r".into()))?; polys.push(ellipse_pts(b[0], b[1], b[2], b[3])); }
        "line" => { let (a, b) = ends.ok_or_else(|| Err::V("line needs x1,y1,x2,y2 (or from,to)".into()))?; polys.push(vec![a, b]); }
        "arrow" => { let (a, b) = ends.ok_or_else(|| Err::V("arrow needs x1,y1,x2,y2 (or from,to)".into()))?; polys.push(arrow_pts(a, b)); }
        "polyline" | "polygon" => { let mut p = parse_pts(op.get("pts"), oy)?; if kind == "polygon" { p.push(p[0]); } polys.push(p); }
        _ => bad!("unknown shape kind {:?} (line rect ellipse circle arrow polyline polygon)", kind),
    }
    if let Some(f) = &fill {   // a filled ink shape = a wide highlighter pass under it
        if let Some(b) = bx.filter(|_| kind == "rect") {
            let hh = b[3].max(2.0);
            let inset = (hh / 2.0).min(b[2] / 2.0);
            arr(doc, "strokes").push(make_stroke(&[(b[0] + inset, b[1] + hh / 2.0), (b[0] + b[2] - inset, b[1] + hh / 2.0)], "hl", f, hh, 6.0, None));
        }
    }
    let n = polys.len();
    for p in polys { arr(doc, "strokes").push(make_stroke(&p, "pen", &c, w, 3.0, gs(op, "ls"))); }
    Ok(json!({"ok": true, "strokes": n}))
}

fn op_highlight(doc: &mut Value, op: &Value) -> R<Value> {
    let oy = off_y(op);
    let mut rects = vec![];
    if let Some(r) = op.get("rect").and_then(|x| rect_of(x, oy)) { rects.push(r); }
    if let Some(Value::Array(a)) = op.get("rects") { for x in a { if let Some(r) = rect_of(x, oy) { rects.push(r); } } }
    if let Some(m) = gs(op, "match") {
        let found = match_rects(doc, m);
        if found.is_empty() { bad!("no text element or OCR line contains {:?} (try ink_inspect, or give rect)", m); }
        rects.extend(found);
    }
    if rects.is_empty() { bad!("highlight needs rect:[x0,y0,x1,y1] | rects | match"); }
    let style = gs(op, "style").unwrap_or("highlight");
    let pad = gf(op, "pad").unwrap_or(3.0);
    let c = colour(op, "c", if style == "highlight" { "#f6ca45" } else { "#ff4d4d" });
    let mut n = 0;
    for r in &rects {
        let (x0, y0, x1, y1) = (r[0] - pad, r[1] - pad, r[2] + pad, r[3] + pad);
        let (w, h) = (x1 - x0, y1 - y0);
        match style {
            "underline" => { arr(doc, "strokes").push(make_stroke(&[(x0, y1), (x1, y1)], "pen", &c, gf(op, "width").unwrap_or(3.0), 3.0, None)); n += 1; }
            "strike" => { arr(doc, "strokes").push(make_stroke(&[(x0, (y0 + y1) / 2.0), (x1, (y0 + y1) / 2.0)], "pen", &c, gf(op, "width").unwrap_or(3.0), 3.0, None)); n += 1; }
            _ => {
                let rows = (h / 40.0).ceil().max(1.0) as usize;   // tall block: several highlighter passes
                let rh = h / rows as f64;
                let inset = (rh / 2.0).min(w / 2.0);
                for i in 0..rows {
                    let cy = y0 + rh * (i as f64 + 0.5);
                    let mut st = make_stroke(&[(x0 + inset, cy), (x1 - inset, cy)], "hl", &c, rh, 6.0, None);
                    if let Some(bm) = gs(op, "blend") { st.as_object_mut().unwrap().insert("bm".into(), bm.into()); }
                    arr(doc, "strokes").push(st);
                    n += 1;
                }
            }
        }
    }
    Ok(json!({"ok": true, "strokes": n, "regions": rects.len()}))
}

fn op_text(doc: &mut Value, op: &Value) -> R<Value> {
    let text = gs(op, "text").ok_or_else(|| Err::V("text needs \"text\"".into()))?;
    let (x, y) = (gf(op, "x").unwrap_or(50.0), gf(op, "y").unwrap_or(60.0) + off_y(op));
    let size = gf(op, "size").unwrap_or(28.0);
    let longest = text.split('\n').map(|l| l.chars().count()).max().unwrap_or(1) as f64;
    let w = gf(op, "w").unwrap_or((longest * size * 0.55 + 16.0).clamp(80.0, (PAGE_W - x - 20.0).max(80.0)));
    let h = gf(op, "h").unwrap_or_else(|| est_h(text, size, w));
    let mut e = Map::new();
    e.insert("id".into(), new_id().into());
    e.insert("type".into(), if gs(op, "kind") == Some("sticky") { "sticky" } else { "text" }.into());
    for (k, v) in [("x", x), ("y", y), ("w", w), ("h", h), ("size", size)] { e.insert(k.into(), r1(v).into()); }
    e.insert("text".into(), text.into());
    e.insert("c".into(), colour(op, "c", "#f2f2f2").into());
    for (k, src) in [("ff", "font"), ("al", "align"), ("bg", "bg"), ("link", "link")] {
        if let Some(v) = gs(op, src).or_else(|| if k == "ff" { gs(op, "ff") } else { None }) { e.insert(k.into(), if k == "bg" { named_colour(v).into() } else if k == "al" { match v { "center" => "c", "right" => "r", o => o }.into() } else { v.into() }); }
    }
    if let Some(r) = gf(op, "rot") { e.insert("rot".into(), r.into()); }
    e.insert("ts".into(), ((now() * 1000.0) as i64).into());
    let id = e["id"].clone();
    arr(doc, "elements").push(Value::Object(e));
    Ok(json!({"ok": true, "id": id, "box": [x, y, x + w, y + h]}))
}

fn region_move(doc: &mut Value, op: &Value) -> R<Value> {
    let (sel, rects) = select(doc, op)?;
    let (mut dx, mut dy) = (gf(op, "dx").unwrap_or(0.0), gf(op, "dy").unwrap_or(0.0));
    if let Some(to) = op.get("to") {   // move the selection's top-left to [x,y] (+ page)
        let t = parse_pts(Some(&json!([to])), off_y(op))?[0];
        let bb = sel_bb(doc, &sel).ok_or_else(|| Err::V("nothing in the region".into()))?;
        dx = t.0 - bb[0]; dy = t.1 - bb[1];
    }
    for &i in &sel.st { move_stroke(&mut arr(doc, "strokes")[i], dx, dy); }
    for &i in &sel.el { move_el(&mut arr(doc, "elements")[i], dx, dy); }
    let _ = rects;
    Ok(json!({"ok": true, "strokes": sel.st.len(), "elements": sel.el.len(), "dx": dx, "dy": dy}))
}
fn sel_bb(doc: &Value, sel: &Sel) -> Option<[f64; 4]> {
    let mut bb = [f64::MAX, f64::MAX, f64::MIN, f64::MIN];
    let mut any = false;
    let mut add = |b: [f64; 4]| { any = true; bb = [bb[0].min(b[0]), bb[1].min(b[1]), bb[2].max(b[2]), bb[3].max(b[3])]; };
    for &i in &sel.st { if let Some(b) = stroke_bb(&doc["strokes"][i]) { add(b); } }
    for &i in &sel.el { add(el_bb(&doc["elements"][i])); }
    if any { Some(bb) } else { None }
}

fn region_scale(doc: &mut Value, op: &Value) -> R<Value> {
    let (sel, _) = select(doc, op)?;
    let f = gf(op, "factor").unwrap_or(1.0);
    let (sx, sy) = (gf(op, "sx").unwrap_or(f), gf(op, "sy").unwrap_or(f));
    let bb = sel_bb(doc, &sel).ok_or_else(|| Err::V("nothing in the region".into()))?;
    let (ox, oy) = match op.get("origin") {
        Some(Value::String(s)) if s == "center" => ((bb[0] + bb[2]) / 2.0, (bb[1] + bb[3]) / 2.0),
        Some(Value::Array(_)) => { let p = parse_pts(Some(&json!([op["origin"]])), off_y(op))?[0]; p }
        _ => (bb[0], bb[1]),
    };
    let avg = (sx.abs() + sy.abs()) / 2.0;
    for &i in &sel.st {
        let st = &mut arr(doc, "strokes")[i];
        if let Some(p) = st.get_mut("pts").and_then(|p| p.as_array_mut()) {
            for pt in p { if let Some(c) = pt.as_array_mut() { let (x, y) = (c[0].as_f64().unwrap_or(0.0), c[1].as_f64().unwrap_or(0.0)); c[0] = r1(ox + (x - ox) * sx).into(); c[1] = r1(oy + (y - oy) * sy).into(); } }
        }
        let w = fnum(st.get("w"), 2.0);
        st.as_object_mut().unwrap().insert("w".into(), r1((w * avg).max(0.5)).into());
    }
    for &i in &sel.el {
        let e = &mut arr(doc, "elements")[i];
        let o = e.as_object_mut().unwrap();
        let g = |o: &Map<String, Value>, k: &str| o.get(k).and_then(|v| v.as_f64()).unwrap_or(0.0);
        let (x, y, w, h) = (g(o, "x"), g(o, "y"), g(o, "w"), g(o, "h"));
        for (k, v) in [("x", ox + (x - ox) * sx), ("y", oy + (y - oy) * sy), ("w", w * sx), ("h", h * sy)] { o.insert(k.into(), r1(v).into()); }
        if matches!(o.get("type").and_then(|t| t.as_str()), Some("text") | Some("sticky") | Some("shape")) {
            let s = g(o, "size"); if s > 0.0 { o.insert("size".into(), r1(s * avg).into()); }
        }
    }
    Ok(json!({"ok": true, "strokes": sel.st.len(), "elements": sel.el.len()}))
}

fn region_delete(doc: &mut Value, op: &Value) -> R<Value> {
    let (sel, _) = select(doc, op)?;
    let (a, b) = (sel.st.len(), sel.el.len());
    let (s, e): (std::collections::HashSet<usize>, std::collections::HashSet<usize>) = (sel.st.into_iter().collect(), sel.el.into_iter().collect());
    let mut i = 0; arr(doc, "strokes").retain(|_| { i += 1; !s.contains(&(i - 1)) });
    let mut j = 0; arr(doc, "elements").retain(|_| { j += 1; !e.contains(&(j - 1)) });
    Ok(json!({"ok": true, "deleted_strokes": a, "deleted_elements": b}))
}

fn region_font(doc: &mut Value, op: &Value) -> R<Value> {
    let mut op2 = op.clone();
    if op2.get("region").is_none() { // default: text-bearing elements only
        op2.as_object_mut().unwrap().entry("types").or_insert(json!(["text", "sticky"]));
    } else if let Some(r) = op2.get_mut("region").and_then(|r| r.as_object_mut()) { r.entry("types").or_insert(json!(["text", "sticky"])); }
    let (sel, _) = select(doc, &op2)?;
    let mut n = 0;
    for &i in &sel.el {
        let e = &mut arr(doc, "elements")[i];
        if !matches!(el_type(e), "text" | "sticky") { continue; }
        let o = e.as_object_mut().unwrap();
        let cur = o.get("size").and_then(|v| v.as_f64()).unwrap_or(28.0);
        let new = if let Some(s) = gf(op, "size") { s } else if let Some(f) = gf(op, "scale") { cur * f } else if let Some(d) = gf(op, "delta") { cur + d } else { cur };
        let new = new.clamp(6.0, 400.0);
        o.insert("size".into(), r1(new).into());
        if let Some(c) = gs(op, "color").or_else(|| gs(op, "c")) { o.insert("c".into(), named_colour(c).into()); }
        if let Some(f) = gs(op, "font").or_else(|| gs(op, "ff")) { o.insert("ff".into(), f.into()); }
        if let Some(a) = gs(op, "align") { o.insert("al".into(), match a { "center" => "c", "right" => "r", "left" => "l", x => x }.into()); }
        if (new - cur).abs() > 1e-6 {
            let (text, w) = (o.get("text").and_then(|t| t.as_str()).unwrap_or("").to_string(), o.get("w").and_then(|v| v.as_f64()).unwrap_or(300.0));
            o.insert("h".into(), est_h(&text, new, w).into());
        }
        n += 1;
    }
    Ok(json!({"ok": true, "elements": n}))
}

fn region_recolor(doc: &mut Value, op: &Value) -> R<Value> {
    let (sel, _) = select(doc, op)?;
    let c = named_colour(gs(op, "color").or_else(|| gs(op, "c")).ok_or_else(|| Err::V("recolor needs color".into()))?);
    for &i in &sel.st { arr(doc, "strokes")[i].as_object_mut().unwrap().insert("c".into(), c.clone().into()); }
    for &i in &sel.el { arr(doc, "elements")[i].as_object_mut().unwrap().insert("c".into(), c.clone().into()); }
    Ok(json!({"ok": true, "strokes": sel.st.len(), "elements": sel.el.len()}))
}

fn region_copy(doc: &mut Value, op: &Value) -> R<Value> {
    let (sel, _) = select(doc, op)?;
    let (dx, dy) = (gf(op, "dx").unwrap_or(30.0), gf(op, "dy").unwrap_or(30.0) + 0.0);
    let ss: Vec<Value> = sel.st.iter().map(|&i| doc["strokes"][i].clone()).collect();
    let es: Vec<Value> = sel.el.iter().map(|&i| doc["elements"][i].clone()).collect();
    for mut s in ss { move_stroke(&mut s, dx, dy); s.as_object_mut().map(|o| o.remove("ts")); arr(doc, "strokes").push(s); }
    for mut e in es { new_el_id_for(&mut e); move_el(&mut e, dx, dy); arr(doc, "elements").push(e); }
    Ok(json!({"ok": true, "strokes": sel.st.len(), "elements": sel.el.len()}))
}

fn region_set(doc: &mut Value, op: &Value) -> R<Value> {
    let (sel, _) = select(doc, op)?;
    let set = op.get("set").and_then(|s| s.as_object()).ok_or_else(|| Err::V("set needs {\"set\": {field: value, ...}} (element/stroke fields; null removes)".into()))?;
    for &i in &sel.el {
        let o = arr(doc, "elements")[i].as_object_mut().unwrap();
        for (k, v) in set { if v.is_null() { o.remove(k); } else if k != "id" { o.insert(k.clone(), v.clone()); } }
    }
    if op.get("strokes").and_then(|b| b.as_bool()).unwrap_or(true) {
        for &i in &sel.st {
            let o = arr(doc, "strokes")[i].as_object_mut().unwrap();
            for (k, v) in set { if k != "pts" && k != "id" { if v.is_null() { o.remove(k); } else { o.insert(k.clone(), v.clone()); } } }
        }
    }
    Ok(json!({"ok": true, "strokes": sel.st.len(), "elements": sel.el.len()}))
}

// ---------------------------------------------------------------- pages
fn item_page(cy: f64, pages: usize) -> usize { ((cy / PAGE_H).floor().max(0.0) as usize).min(pages.saturating_sub(1)) }

/// Rebuild the note with page `new_order[i]` (Some(old index) or None = blank page) at position i.
fn remap_pages(doc: &mut Value, new_order: &[Option<usize>]) -> R<()> {
    let old_pages = as_i(doc.get("pages"), 1).max(1) as usize;
    let first_of = |old: usize| new_order.iter().position(|o| *o == Some(old));
    let strokes = std::mem::take(arr(doc, "strokes"));
    let mut keep = vec![];
    for mut st in strokes {
        let cy = stroke_bb(&st).map(|b| (b[1] + b[3]) / 2.0).unwrap_or(0.0);
        let op = item_page(cy, old_pages);
        if let Some(np) = first_of(op) { move_stroke(&mut st, 0.0, (np as f64 - op as f64) * PAGE_H); keep.push(st); }
    }
    *arr(doc, "strokes") = keep;
    let els = std::mem::take(arr(doc, "elements"));
    let mut keep = vec![];
    for mut e in els {
        let b = el_bb(&e);
        let op = item_page((b[1] + b[3]) / 2.0, old_pages);
        if let Some(np) = first_of(op) { move_el(&mut e, 0.0, (np as f64 - op as f64) * PAGE_H); keep.push(e); }
    }
    *arr(doc, "elements") = keep;
    let o = doc.as_object_mut().unwrap();
    o.insert("pages".into(), new_order.len().max(1).into());
    if let Some(Value::Array(m)) = o.get("marks").cloned() {
        o.insert("marks".into(), Value::Array(new_order.iter().enumerate().filter(|(_, v)| v.map(|old| m.iter().any(|x| x.as_i64() == Some(old as i64))).unwrap_or(false)).map(|(i, _)| i.into()).collect()));
    }
    for key in ["tabs", "ocr"] {
        if let Some(Value::Array(a)) = o.get(key).cloned() {
            let pk = if key == "tabs" { "page" } else { "page" };
            let out: Vec<Value> = a.into_iter().filter_map(|mut t| { let old = t.get(pk).and_then(|v| v.as_i64()).unwrap_or(0) as usize; let np = first_of(old)?; t.as_object_mut()?.insert(pk.into(), np.into()); Some(t) }).collect();
            o.insert(key.into(), Value::Array(out));
        }
    }
    if let Some(Value::Object(pt)) = o.get("ptpl").cloned() {
        let mut out = Map::new();
        for (i, v) in new_order.iter().enumerate() { if let Some(old) = v { if let Some(t) = pt.get(&old.to_string()) { out.insert(i.to_string(), t.clone()); } } }
        o.insert("ptpl".into(), Value::Object(out));
    }
    if o.get("pdf").and_then(|p| p.as_bool()).unwrap_or(false) || o.get("pmap").is_some() {
        let pm: Vec<i64> = match o.get("pmap") { Some(Value::Array(a)) if !a.is_empty() => a.iter().map(|v| v.as_i64().unwrap_or(-1)).collect(), _ => (0..old_pages as i64).collect() };
        let np: Vec<i64> = new_order.iter().map(|v| match v { Some(old) => pm.get(*old).copied().unwrap_or(-1), None => -1 }).collect();
        o.insert("pmap".into(), np.into());
    }
    Ok(())
}

fn page_remap(doc: &mut Value, name: &str, op: &Value) -> R<Value> {
    let n = as_i(doc.get("pages"), 1).max(1) as usize;
    let mut order: Vec<Option<usize>> = (0..n).map(Some).collect();
    let pg = |k: &str| gf(op, k).map(|v| v.max(0.0) as usize);
    match name {
        "page.add" => {
            let count = pg("count").unwrap_or(1).clamp(1, 50);
            let at = pg("at").unwrap_or(n).min(n);   // insert before page `at`; default: at the end
            for _ in 0..count { order.insert(at, None); }
        }
        "page.delete" => {
            let p = pg("page").ok_or_else(|| Err::V("page.delete needs page".into()))?;
            if p >= n { bad!("page {} out of range (note has {})", p, n); }
            if n == 1 { bad!("can't delete the only page (use page.clear)"); }
            order.remove(p);
        }
        "page.move" => {
            let (f, t) = (pg("from").ok_or_else(|| Err::V("page.move needs from,to".into()))?, pg("to").ok_or_else(|| Err::V("page.move needs from,to".into()))?);
            if f >= n || t >= n { bad!("page out of range (note has {})", n); }
            let x = order.remove(f); order.insert(t, x);
        }
        _ => {   // page.duplicate: copy page `page` right after itself
            let p = pg("page").ok_or_else(|| Err::V("page.duplicate needs page".into()))?;
            if p >= n { bad!("page {} out of range (note has {})", p, n); }
            // strokes/elements of p are copied below; the remap keeps originals at p and the copy lands on the blank inserted after it
            let src_s: Vec<Value> = doc["strokes"].as_array().map(|a| a.iter().filter(|s| stroke_bb(s).map(|b| item_page((b[1] + b[3]) / 2.0, n) == p).unwrap_or(false)).cloned().collect()).unwrap_or_default();
            let src_e: Vec<Value> = doc["elements"].as_array().map(|a| a.iter().filter(|e| { let b = el_bb(e); item_page((b[1] + b[3]) / 2.0, n) == p }).cloned().collect()).unwrap_or_default();
            order.insert(p + 1, None);
            remap_pages(doc, &order)?;
            for mut s in src_s { move_stroke(&mut s, 0.0, PAGE_H); s.as_object_mut().map(|o| o.remove("ts")); arr(doc, "strokes").push(s); }
            for mut e in src_e { new_el_id_for(&mut e); move_el(&mut e, 0.0, PAGE_H); arr(doc, "elements").push(e); }
            return Ok(json!({"ok": true, "pages": order.len()}));
        }
    }
    remap_pages(doc, &order)?;
    Ok(json!({"ok": true, "pages": order.len()}))
}

fn page_clear(doc: &mut Value, op: &Value) -> R<Value> {
    let n = as_i(doc.get("pages"), 1).max(1) as usize;
    let all = gb(op, "all").unwrap_or(false);
    let p = gf(op, "page").map(|v| v.max(0.0) as usize);
    if p.is_none() && !all { bad!("page.clear needs page (or all:true)"); }
    let in_page = |cy: f64| all || Some(item_page(cy, n)) == p;
    let (mut a, mut b) = (0, 0);
    arr(doc, "strokes").retain(|s| { let k = stroke_bb(s).map(|bb| in_page((bb[1] + bb[3]) / 2.0)).unwrap_or(false); if k { a += 1; } !k });
    arr(doc, "elements").retain(|e| { let bb = el_bb(e); let k = in_page((bb[1] + bb[3]) / 2.0) && !gb(e, "lock").unwrap_or(false); if k { b += 1; } !k });
    Ok(json!({"ok": true, "cleared_strokes": a, "cleared_elements": b}))
}

fn page_template(doc: &mut Value, op: &Value) -> R<Value> {
    let o = doc.as_object_mut().unwrap();
    let mut t = match gf(op, "page") {
        Some(p) => o.get("ptpl").and_then(|m| m.get(&(p as i64).to_string())).cloned().or_else(|| o.get("tpl").cloned()).unwrap_or_else(|| json!({"kind": "rule", "bg": "#000000"})),
        None => o.get("tpl").cloned().unwrap_or_else(|| json!({"kind": "rule", "bg": "#000000"})),
    };
    let to = t.as_object_mut().ok_or_else(|| Err::V("tpl is not an object".into()))?;
    if let Some(k) = gs(op, "kind") { to.insert("kind".into(), k.into()); }
    if let Some(bg) = gs(op, "bg").or_else(|| gs(op, "paper")) { to.insert("bg".into(), named_colour(bg).into()); }
    for k in ["density", "lw"] { if let Some(v) = gf(op, k) { to.insert(k.into(), (v as i64).into()); } }
    if let Some(d) = gs(op, "date") { to.insert("date".into(), d.into()); }
    match gf(op, "page") {
        Some(p) => { let m = o.entry("ptpl").or_insert_with(|| json!({})); if let Some(mm) = m.as_object_mut() { mm.insert((p as i64).to_string(), t); } }
        None => { o.insert("tpl".into(), t); }
    }
    Ok(json!({"ok": true}))
}

fn note_set(doc: &mut Value, op: &Value) -> R<Value> {
    let o = doc.as_object_mut().unwrap();
    let strs = |v: Option<&Value>| -> Vec<String> { v.and_then(|a| a.as_array()).map(|a| a.iter().filter_map(|x| x.as_str().map(String::from)).collect()).unwrap_or_default() };
    let mut tags: Vec<String> = strs(o.get("tags"));
    if op.get("tags").is_some() { tags = strs(op.get("tags")); }
    for t in strs(op.get("add_tags")) { if !tags.contains(&t) { tags.push(t); } }
    let rm = strs(op.get("remove_tags"));
    tags.retain(|t| !rm.contains(t));
    o.insert("tags".into(), tags.into());
    if let Some(f) = gb(op, "fav") { o.insert("fav".into(), f.into()); }
    for k in ["cover", "lang"] { if let Some(v) = op.get(k) { if v.is_null() { o.remove(k); } else { o.insert(k.into(), v.clone()); } } }
    Ok(json!({"ok": true, "tags": o["tags"]}))
}

fn json_set(doc: &mut Value, op: &Value) -> R<Value> {
    let path = gs(op, "path").ok_or_else(|| Err::V("json.set needs path (JSON pointer, e.g. /tpl/bg)".into()))?;
    let value = op.get("value").cloned().unwrap_or(Value::Null);
    if path.is_empty() || path == "/" { bad!("refusing to replace the whole note"); }
    let (parent, key) = path.rsplit_once('/').unwrap_or(("", path));
    let tgt = if parent.is_empty() { Some(&mut *doc) } else { doc.pointer_mut(parent) };
    match tgt {
        Some(Value::Object(m)) => { if value.is_null() && gb(op, "delete").unwrap_or(false) { m.remove(key); } else { m.insert(key.into(), value); } }
        Some(Value::Array(a)) => { let i: usize = key.parse().map_err(|_| Err::V("array index expected".into()))?; if i >= a.len() { bad!("index out of range"); } a[i] = value; }
        _ => bad!("no such parent {:?}", parent),
    }
    Ok(json!({"ok": true}))
}

fn op_find(doc: &mut Value, op: &Value) -> R<Value> {
    let (sel, rects) = select(doc, op)?;
    let els: Vec<Value> = sel.el.iter().map(|&i| el_summary(&doc["elements"][i])).collect();
    let bb = sel_bb(doc, &sel);
    Ok(json!({"ok": true, "rects": rects, "strokes": sel.st.len(), "elements": els, "bbox": bb}))
}
fn el_summary(e: &Value) -> Value {
    let t: String = gs(e, "text").unwrap_or("").chars().take(80).collect();
    json!({"id": e.get("id"), "type": el_type(e), "box": el_bb(e).iter().map(|v| r1(*v)).collect::<Vec<_>>(), "text": t, "size": e.get("size"), "c": e.get("c"), "kind": e.get("kind")})
}
fn op_inspect(doc: &mut Value, op: &Value) -> R<Value> {
    let pages = as_i(doc.get("pages"), 1).max(1) as usize;
    let page = gf(op, "page").map(|p| p as usize);
    let in_page = |bb: [f64; 4]| page.map(|p| item_page((bb[1] + bb[3]) / 2.0, pages) == p).unwrap_or(true);
    let els: Vec<Value> = doc.get("elements").and_then(|a| a.as_array()).map(|a| a.iter().filter(|e| in_page(el_bb(e))).map(el_summary).collect()).unwrap_or_default();
    let mut per_page = vec![0usize; pages];
    let mut bb = [f64::MAX, f64::MAX, f64::MIN, f64::MIN];
    let mut n = 0;
    for s in doc.get("strokes").and_then(|a| a.as_array()).map(|a| a.as_slice()).unwrap_or(&[]) {
        if let Some(b) = stroke_bb(s) { per_page[item_page((b[1] + b[3]) / 2.0, pages)] += 1; if in_page(b) { n += 1; bb = [bb[0].min(b[0]), bb[1].min(b[1]), bb[2].max(b[2]), bb[3].max(b[3])]; } }
    }
    let ocr: Vec<Value> = doc.get("ocr").and_then(|a| a.as_array()).map(|a| a.iter().filter(|o| page.map(|p| as_i(o.get("page"), 0) as usize == p).unwrap_or(true)).take(200).cloned().collect()).unwrap_or_default();
    Ok(json!({"ok": true, "pages": pages, "tpl": doc.get("tpl"), "page_size": [PAGE_W, PAGE_H], "elements": els, "strokes": {"count": n, "per_page": per_page, "bbox": if n > 0 { json!(bb) } else { Value::Null }},
        "ocr_lines": ocr, "tags": doc.get("tags"), "fav": doc.get("fav")}))
}

// ---------------------------------------------------------------- apply to a note on disk
pub fn apply_to_note(f: &str, n: &str, ops: &[Value], dry: bool) -> R<Value> {
    let p = note_path(f, n)?;
    if !p.exists() { bad!("no such note {}/{} (create it first: ink new)", f, n); }
    let mut g = lock();
    let mut doc = read_json(&p)?;
    let results = apply_ops(&mut doc, ops)?;   // any op failing aborts the whole batch: nothing is written
    let readonly = ops.iter().all(|o| is_readonly(gs(o, "op").unwrap_or("")));
    if readonly || dry { return Ok(json!({"ok": true, "written": false, "results": results})); }
    // pages grow to fit what was drawn
    let mut ymax: f64 = 0.0;
    for s in doc.get("strokes").and_then(|a| a.as_array()).map(|a| a.as_slice()).unwrap_or(&[]) { if let Some(b) = stroke_bb(s) { ymax = ymax.max(b[3]); } }
    for e in doc.get("elements").and_then(|a| a.as_array()).map(|a| a.as_slice()).unwrap_or(&[]) { if !matches!(el_type(e), "connector") { ymax = ymax.max(el_bb(e)[3]); } }
    let need = (ymax / PAGE_H).floor() as i64 + 1;
    let pages = as_i(doc.get("pages"), 1).max(need);
    doc.as_object_mut().unwrap().insert("pages".into(), pages.into());
    // undo point: the state before this batch (ink undo restores it)
    let vd = with_suffix(&p, ".versions");
    fs::create_dir_all(&vd)?;
    let vf = vd.join(format!("{}.json", strftime("%Y%m%d-%H%M%S")));
    if !vf.exists() { copy2(&p, &vf)?; }
    snapshot(&p)?;
    write_atomic(&p, dumps_compact(&doc).as_bytes(), ".json.tmp")?;
    g.insert(p.clone(), now());
    drop(g);
    let mt = mtime(&p)?;
    let notified = connected();
    if notified { enqueue(json!({"op": "sync", "note": format!("{}/{}", f, n), "reason": "agent ops"})); }
    Ok(json!({"ok": true, "written": true, "mtime": mt, "pages": pages, "results": results, "app_notified": notified}))
}

#[cfg(test)]
mod tests {
    use super::*;
    fn base() -> Value { json!({"strokes": [], "pages": 1, "elements": [], "tpl": {"kind": "rule", "bg": "#000000"}}) }

    #[test]
    fn draw_highlight_text_and_regions() {
        let mut d = base();
        let r = apply_ops(&mut d, &[
            json!({"op": "rect", "rect": [100, 100, 300, 200], "c": "red"}),
            json!({"op": "ellipse", "cx": 500, "cy": 150, "r": 40, "as": "object"}),
            json!({"op": "arrow", "x1": 10, "y1": 10, "x2": 90, "y2": 90}),
            json!({"op": "text", "x": 100, "y": 400, "text": "hello world", "size": 30}),
            json!({"op": "highlight", "match": "hello"}),
        ]).unwrap();
        assert_eq!(r.len(), 5);
        assert_eq!(alen(&d, "strokes"), 3 + 1);   // rect, arrow (2 pen) ... + one highlighter pass
        assert_eq!(alen(&d, "elements"), 2);
        // region font
        apply_ops(&mut d, &[json!({"op": "region.font", "region": {"rect": [0, 390, 1000, 500]}, "size": 60, "color": "#ff0000"})]).unwrap();
        let t = d["elements"].as_array().unwrap().iter().find(|e| el_type(e) == "text").unwrap();
        assert_eq!(t["size"].as_f64(), Some(60.0));
        assert_eq!(t["c"], "#ff0000");
        // move everything in the rect box
        apply_ops(&mut d, &[json!({"op": "region.move", "region": {"rect": [90, 90, 310, 210]}, "dx": 50, "dy": 25})]).unwrap();
        let bb = stroke_bb(&d["strokes"][0]).unwrap();
        assert!(bb[0] > 140.0 && bb[1] > 120.0, "{:?}", bb);
        // delete
        let r = apply_ops(&mut d, &[json!({"op": "region.delete", "region": {"match": "hello"}})]).unwrap();
        assert_eq!(r[0]["deleted_elements"], 1);
        // errors are tagged and abort
        let e = apply_ops(&mut d, &[json!({"op": "nope"})]).unwrap_err();
        assert!(e.to_string().contains("unknown op"), "{}", e);
        assert!(apply_ops(&mut d, &[json!({"op": "region.move", "dx": 1})]).is_err());
    }

    #[test]
    fn pages_and_template() {
        let mut d = base();
        apply_ops(&mut d, &[json!({"op": "page.add", "count": 2}), json!({"op": "text", "page": 2, "x": 10, "y": 10, "text": "third"}), json!({"op": "page.template", "page": 1, "bg": "#ffffff", "kind": "grid"})]).unwrap();
        assert_eq!(d["pages"], 3);
        assert_eq!(d["ptpl"]["1"]["bg"], "#ffffff");
        apply_ops(&mut d, &[json!({"op": "page.move", "from": 2, "to": 0})]).unwrap();
        assert!(d["elements"][0]["y"].as_f64().unwrap() < PAGE_H);
        apply_ops(&mut d, &[json!({"op": "page.delete", "page": 0})]).unwrap();
        assert_eq!(d["pages"], 2);
        assert_eq!(alen(&d, "elements"), 0);
        apply_ops(&mut d, &[json!({"op": "note.set", "add_tags": ["x"], "fav": true}), json!({"op": "json.set", "path": "/tpl/bg", "value": "#123456"})]).unwrap();
        assert_eq!(d["tags"][0], "x");
        assert_eq!(d["tpl"]["bg"], "#123456");
    }

    #[test]
    fn note_file_roundtrip_and_queue() {
        crate::selftest::setup();
        let p = note_path("_agenttest", "n1").unwrap();
        fs::create_dir_all(p.parent().unwrap()).unwrap();
        fs::write(&p, dumps_compact(&base())).unwrap();
        let r = apply_to_note("_agenttest", "n1", &[json!({"op": "line", "x1": 0, "y1": 0, "x2": 100, "y2": 100})], false).unwrap();
        assert_eq!(r["written"], true);
        assert_eq!(read_json(&p).unwrap()["strokes"].as_array().unwrap().len(), 1);
        assert!(with_suffix(&p, ".versions").exists());
        // atomic: a failing batch writes nothing
        assert!(apply_to_note("_agenttest", "n1", &[json!({"op": "line", "x1": 0, "y1": 0, "x2": 5, "y2": 5}), json!({"op": "boom"})], false).is_err());
        assert_eq!(read_json(&p).unwrap()["strokes"].as_array().unwrap().len(), 1);
        // folder ops
        assert!(folder_op(&json!({"op": "rmdir", "name": "_agenttest"})).is_err());
        let r = folder_op(&json!({"op": "rmdir", "name": "_agenttest", "force": true})).unwrap();
        assert_eq!(r["trashed"].as_array().unwrap().len(), 1);
        // queue: enqueue -> next -> ack -> wait_ack
        let id = enqueue(json!({"op": "toast", "text": "hi"}));
        let n = next(0, 0.2);
        assert!(n["cmds"].as_array().unwrap().iter().any(|c| c["id"] == id.as_str()));
        post_ack(&json!({"id": id, "ok": true, "message": "done"})).unwrap();
        assert_eq!(wait_ack(&id, 0.5).unwrap()["message"], "done");
        assert!(connected());
        let seq = n["seq"].as_u64().unwrap();
        assert!(next(seq, 0.2)["cmds"].as_array().unwrap().is_empty());
    }
}
