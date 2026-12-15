//! Port of server.py selftest(): shared by `cargo test` and `ink-server --selftest`.
use crate::cfg::*;
use crate::http::timeline_data;
use crate::ocr::*;
use crate::render::*;
use crate::search::*;
use crate::store::*;
use crate::util::*;
use crate::web;
use serde_json::{json, Value};
use std::fs;
use std::io::{Read, Write};
use std::path::Path;
use std::sync::Once;

pub fn setup() {
    static ONCE: Once = Once::new();
    ONCE.call_once(|| {
        let base = std::env::temp_dir().join(format!("ink-selftest-{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(&base).unwrap();
        let set = |k: &str, v: &str| std::env::set_var(k, v);
        set("INK_ROOT", base.join("root").to_str().unwrap());
        set("INK_CACHE", base.join("cache").to_str().unwrap());
        set("INK_CONFIG", base.join("config").to_str().unwrap());
        set("INK_CAT", base.join("cat").to_str().unwrap());
        set("INK_INBOX", base.join("inbox").to_str().unwrap());
        set("INK_RECALL_ROOT", base.join("recall").to_str().unwrap());
        set("INK_FREELLM_STATE", base.join("freellm/state.json").to_str().unwrap());
        fs::write(base.join("empty.env"), "").unwrap();
        set("FREELLM_ENV", base.join("empty.env").to_str().unwrap());
        fs::create_dir_all(&cfg().root).unwrap();
    });
}

pub fn run() {
    setup();
    names(); widths(); rendering(); timeline(); outline(); transcription_helpers(); audio(); device_activity();
    web_pure(); merge(); podcast(); elements(); transfers(); chat_images(); matcher(); json();
}

fn expect_err<T>(r: R<T>) -> bool { r.is_err() }

pub fn names() {
    assert!(!lang_hint(Some("hinglish")).is_empty() && lang_hint(Some("auto")).is_empty() && lang_hint(None).is_empty());
    for bad in ["", "../x", "a/b", ".hidden", " pad", &"x".repeat(90)] { assert!(expect_err(safe(bad)), "accepted {:?}", bad); }
    assert!(safe("2026-09-28 1830").is_ok() && safe("Ratio (TSD) notes").is_ok());
    assert_eq!(safe_folder("test/test 2").unwrap(), "test/test 2");
    for bad in ["a//b", "../x", "a/../b", "/abs"] { assert!(expect_err(safe_folder(bad)), "accepted folder {:?}", bad); }
    let ips = crate::auth::own_ips();
    assert!(ips.contains("127.0.0.1") && ips.contains("::1"));
    // who counts as local: a direct caller from elsewhere never does, whatever header it sends
    use crate::http::is_remote;
    assert!(!is_remote("127.0.0.1", None, &ips));
    assert!(is_remote("203.0.113.9", None, &ips));
    assert!(is_remote("203.0.113.9", Some("127.0.0.1"), &ips));
    assert!(is_remote("127.0.0.1", Some("203.0.113.9"), &ips));
    assert!(is_remote("127.0.0.1", Some("127.0.0.1, 203.0.113.9"), &ips));   // caller-sent entry in front of the proxy's
}

pub fn widths() {
    let nat = json!({"w": 2, "pk": "natural", "sens": 2, "pts": [[0, 0, 0.1], [10, 0, 0.9]]});
    assert!(width_at(&nat, 1) > width_at(&nat, 0));
    let ball = json!({"w": 2, "pk": "ball", "pts": [[0, 0, 0.1], [10, 0, 0.9]]});
    assert!(width_at(&ball, 0) == width_at(&ball, 1) && width_at(&ball, 0) == 2.0);
    let cal = json!({"w": 2, "pk": "cal", "pts": [[0, 0, 0.5], [10, 10, 0.5], [20, 0, 0.5]]});
    assert!(width_at(&cal, 2) > width_at(&cal, 1));
}

fn px(pm: &tiny_skia::Pixmap, x: f64, y: f64) -> [u8; 3] {
    let i = (y as usize * pm.width() as usize + x as usize) * 4;
    let d = pm.data();
    [d[i], d[i + 1], d[i + 2]]
}
fn rd(doc: Value) -> tiny_skia::Pixmap { render_pixmap(&doc, None, None).unwrap() }
fn dark_count(pm: &tiny_skia::Pixmap, x0: i64, x1: i64, y0: i64, y1: i64) -> usize {
    let mut n = 0;
    for x in x0..x1 { for y in y0..y1 { if px(pm, x as f64, y as f64).iter().max().unwrap() < &100 { n += 1; } } }
    n
}

pub fn rendering() {
    let s = RENDER_SCALE;
    let pm = rd(json!({"pages": 2, "strokes": [
        {"w": 3, "pressured": true, "pts": [[100, 100, 0.5], [300, 150, 0.8]]},
        {"w": 3, "c": "#5ac8fa", "pts": [[100, 400, 0.5], [300, 400, 0.5]]},
        {"w": 14, "t": "hl", "c": "#f6ca45", "pts": [[100, 700, 0.5], [300, 700, 0.5]]}]}));
    assert!(*px(&pm, 200.0 * s, 125.0 * s).iter().min().unwrap() > 200, "white pen");
    assert!(px(&pm, 200.0 * s, 400.0 * s)[2] > 200, "blue pen");
    assert!(px(&pm, 200.0 * s, 700.0 * s)[0] > 90, "highlighter");
    // PNG round trip
    let out = std::env::temp_dir().join(format!("ink-selftest-{}.png", std::process::id()));
    save_png(&pm, &out).unwrap();
    let im = image::open(&out).unwrap().to_rgb8();
    assert_eq!((im.width(), im.height()), (pm.width(), pm.height()));
    let _ = fs::remove_file(&out);
    let pm = rd(json!({"pages": 1, "tpl": {"kind": "grid", "bg": "#ffffff"}, "strokes": [
        {"w": 3, "c": "#000000", "pts": [[100, 100, 0.5], [300, 100, 0.5]]},
        {"w": 14, "t": "hl", "c": "#f6ca45", "pts": [[100, 100, 0.5], [300, 100, 0.5]]}]}));
    assert!(*px(&pm, 200.0 * s, 100.0 * s).iter().max().unwrap() < 60, "black ink stays on top of highlight");
    assert!(px(&pm, 200.0 * s, 106.0 * s)[2] < 200, "highlight tints white paper");
    assert!(*px(&pm, 5.0, 5.0).iter().min().unwrap() > 240, "paper is white");
    let blank = json!({"kind": "blank", "bg": "#ffffff"});
    let pm = rd(json!({"pages": 1, "tpl": blank, "elements": [{"type": "shape", "kind": "line", "c": "#000000", "size": 4, "x": 100, "y": 200, "w": 200, "h": 1, "pts": [[0, 0], [1, 0]], "lt": "dash"}]}));
    let row: Vec<[u8; 3]> = ((102.0 * s) as i64..(298.0 * s) as i64).map(|x| px(&pm, x as f64, (200.0 * s).floor())).collect();
    assert!(row.iter().any(|p| *p.iter().min().unwrap() > 200) && row.iter().any(|p| *p.iter().max().unwrap() < 60), "dash: gaps and ink both present");
    let pm = rd(json!({"pages": 1, "tpl": blank, "elements": [{"type": "shape", "kind": "line", "c": "#000000", "size": 4, "x": 100, "y": 250, "w": 200, "h": 1, "pts": [[0, 0], [1, 0]]}]}));
    let row: Vec<[u8; 3]> = ((105.0 * s) as i64..(295.0 * s) as i64).map(|x| px(&pm, x as f64, (250.0 * s).floor())).collect();
    assert!(row.iter().all(|p| *p.iter().max().unwrap() < 60), "solid: no gaps");
    let mut arrow = json!({"pages": 1, "tpl": blank, "elements": [{"type": "shape", "kind": "arrow", "c": "#000000", "size": 4, "x": 100, "y": 300, "w": 200, "h": 1, "pts": [[0, 0], [1, 0]]}]});
    let bx = ((95.0 * s) as i64, (280.0 * s) as i64, (115.0 * s) as i64, (320.0 * s) as i64);
    let n_end_only = dark_count(&rd(arrow.clone()), bx.0, bx.1, bx.2, bx.3);
    arrow["elements"][0]["heads"] = json!("both");
    assert!(dark_count(&rd(arrow), bx.0, bx.1, bx.2, bx.3) > n_end_only, "heads=both adds a wing at the start too");
    let pm = rd(json!({"pages": 1, "tpl": blank, "elements": [
        {"id": "sA", "type": "shape", "kind": "rect", "c": "#000000", "size": 2, "x": 100, "y": 100, "w": 80, "h": 80},
        {"id": "sB", "type": "shape", "kind": "rect", "c": "#000000", "size": 2, "x": 400, "y": 100, "w": 80, "h": 80},
        {"type": "connector", "c": "#000000", "size": 4, "x": 180, "y": 130, "w": 220, "h": 20, "heads": "none", "cfrom": {"id": "sA", "fx": 1, "fy": 0.5}, "cto": {"id": "sB", "fx": 0, "fy": 0.5}}]}));
    assert!(*px(&pm, 290.0 * s, 140.0 * s).iter().max().unwrap() < 60, "connector reaches the gap");
    rd(json!({"pages": 1, "elements": [{"type": "connector", "c": "#000000", "size": 4, "x": 0, "y": 0, "w": 10, "h": 10, "cfrom": {"id": "gone", "fx": 0.5, "fy": 0.5}, "cto": {"x": 50, "y": 50}}]}));
    let pm = rd(json!({"pages": 1, "tpl": blank, "elements": [{"type": "table", "c": "#000000", "size": 3, "x": 100, "y": 100, "w": 300, "h": 200,
        "tbl": {"rows": [0.5, 0.5], "cols": [0.5, 0.5], "cells": {"0,0": {"t": "hi"}}, "merge": [[0, 1, 2, 1]]}}]}));
    assert!(*px(&pm, 175.0 * s, 200.0 * s).iter().max().unwrap() < 60, "unmerged column: middle row divider drawn");
    assert!(*px(&pm, 325.0 * s, 200.0 * s).iter().min().unwrap() > 200, "merged column: interior divider skipped");
    assert!(((106.0 * s) as i64..(140.0 * s) as i64).any(|x| *px(&pm, x as f64, (112.0 * s).floor()).iter().max().unwrap() < 60) || ((106.0 * s) as i64..(240.0 * s) as i64).any(|x| (150..200).any(|y| *px(&pm, x as f64, y as f64).iter().max().unwrap() < 60)), "cell text drew ink");
    // rotated element + sticky text
    rd(json!({"pages": 1, "tpl": blank, "elements": [{"type": "sticky", "x": 100, "y": 100, "w": 200, "h": 100, "rot": 30, "text": "Alpha beta"}, {"type": "tape", "x": 0, "y": 0, "w": 50, "h": 20, "c": "#6e8cc8"}]}));
}

pub fn timeline() {
    let s = |ts: Value, dur: Value, x: f64, y: f64| { let mut o = json!({"pts": [[x, y, 0.5]]}); if !ts.is_null() { o["ts"] = ts; o["dur"] = dur; } o };
    let doc = json!({"strokes": [s(1000.into(), 200.into(), 10.0, 10.0), s(1500.into(), 100.into(), 20.0, 20.0), s(Value::Null, 0.into(), 5.0, 5.0), s(70000.into(), 50.into(), 30.0, PAGE_H + 30.0)]});
    let tl = timeline_data(&doc, None, None);
    assert_eq!(tl["summary"], json!({"first_ts": 1000, "last_ts": 70000, "active_ms": 350, "strokes": 3}));
    assert_eq!(tl["gaps"], json!([{"start": 1600, "end": 70000, "seconds": 68.4}]));
    assert!(tl["strokes"][2]["page"] == 1 && tl["strokes"][0]["t"] == "pen");
}

pub fn outline() {
    let pdf = std::env::temp_dir().join(format!("ink-selftest-{}.pdf", std::process::id()));
    let py = "import sys\nfrom pypdf import PdfWriter\nw = PdfWriter()\nfor _ in range(3): w.add_blank_page(width=200, height=200)\ntop = w.add_outline_item('Chapter 1', 0)\nw.add_outline_item('Section 1.1', 1, parent=top)\nw.add_outline_item('Chapter 2', 2)\nw.write(open(sys.argv[1], 'wb'))";
    let r = run_cmd(std::process::Command::new("python3").args(["-c", py]).arg(&pdf), None, 30.0);
    if r.map(|r| r.code != 0).unwrap_or(true) { eprintln!("skip outline test: pypdf unavailable"); return; }
    let ol = crate::ext::pdf_outline(&pdf);
    let got: Vec<(String, i64, i64)> = ol.as_array().unwrap().iter().map(|e| (e["title"].as_str().unwrap().into(), e["page"].as_i64().unwrap(), e["level"].as_i64().unwrap())).collect();
    assert_eq!(got, vec![("Chapter 1".to_string(), 0, 0), ("Section 1.1".to_string(), 1, 1), ("Chapter 2".to_string(), 2, 0)]);
    assert_eq!(crate::ext::pdf_outline(Path::new("/tmp/does-not-exist.pdf")), json!([]));
    let _ = fs::remove_file(&pdf);
}

pub fn transcription_helpers() {
    let tape_doc = json!({"strokes": [{"pts": [[50, 50, 0], [60, 60, 0]]}, {"pts": [[50, 500, 0]]}], "elements": [{"type": "tape", "x": 0, "y": 40, "w": 1000, "h": 40}]});
    assert_eq!(untaped(&tape_doc)["strokes"], json!([{"pts": [[50, 500, 0]]}]));
    assert_eq!(untaped(&tape_doc)["elements"], json!([]));
    let ps = page_strokes(&json!({"strokes": [{"pts": [[5, 10, 0]]}, {"pts": [[5, PAGE_H * 2.0 + 3.0, 0]]}, {"pts": []}]}));
    assert_eq!(ps.keys().cloned().collect::<Vec<_>>(), vec![0, 2]);
    assert_eq!(typed_text(&json!({"elements": [{"type": "text", "y": 90, "x": 0, "text": "b"}, {"type": "text", "y": 10, "x": 0, "text": "a"}, {"type": "tape", "y": 0}]})), "a\nb");
    let doc_ocr = json!({"ocr": [{"page": 0, "text": "buy milk and eggs", "box": [10, 10, 200, 40]}]});
    assert_eq!(ocr_snippet(&doc_ocr, "milk", None), Some("buy milk and eggs".into()));
    assert_eq!(ocr_snippet(&doc_ocr, "xyz", None), None);
    assert_eq!(ocr_snippet(&json!({}), "milk", None), None);
}

pub fn audio() {
    let tmp = tmpdir("ink-st-audio-");
    let js = tmp.join("note.json");
    fs::write(&js, "{}").unwrap();
    let assets = with_suffix(&js, ".assets");
    fs::create_dir_all(&assets).unwrap();
    fs::write(assets.join("rec-1.m4a"), b"fake-audio").unwrap();
    let r1 = transcribe_audio(&js, "rec-1.m4a", &|_| Ok(r#"{"segments":[{"start_s":0.0,"end_s":2.0,"text":"hello there"}]}"#.into())).unwrap();
    assert_eq!(r1["segments"], json!([{"start_s": 0.0, "end_s": 2.0, "text": "hello there"}]));
    assert!(assets.join("rec-1.m4a.transcript.json").exists());
    let r2 = transcribe_audio(&js, "rec-1.m4a", &|_| panic!("cache hit must not call STT again")).unwrap();
    assert_eq!(r2, r1);
    fs::write(assets.join("rec-2.m4a"), b"x").unwrap();
    assert_eq!(transcribe_audio(&js, "rec-2.m4a", &|_| Ok(r#"{"segments":[]}"#.into())).unwrap(), json!({"segments": []}));
    fs::write(assets.join("rec-3.m4a"), b"x").unwrap();
    assert_eq!(transcribe_audio(&js, "rec-3.m4a", &|_| Ok("not json at all".into())).unwrap(), json!({"segments": []}));
    let _ = fs::remove_dir_all(&tmp);
}

pub fn device_activity() {
    use crate::auth::*;
    if !cfg().fg.join("focusguard").exists() {
        // no privacy classifier (INK_FG): the gate must fail closed, so even an ordinary app counts as private
        let row = write_device_frame("Test Tablet", "com.android.chrome", "notes", "Chrome", now(), b"\xff\xd8\xff\xe0fake-jpeg-bytes").unwrap();
        assert_eq!(row["private"], true);
        assert!(Path::new(&format!("{}.private", cfg().recall_root.join(strftime("%Y-%m-%d")).join(row["file"].as_str().unwrap()).display())).exists());
        return;
    }
    assert_eq!(device_slug("Xiaomi 2410CRP4CI"), "Xiaomi-2410CRP4CI");
    assert_eq!(device_slug(""), "device");
    record_device_activity("Test Tablet", &[json!({"package": "com.android.chrome", "label": "Chrome", "title": "CAT prep - quant"}), json!({"package": "com.example.private", "label": "Private", "title": "private video"})], None);
    let live = read_json(&cfg().devices_live).unwrap();
    assert_eq!(live["Test Tablet"]["package"], "com.example.private");
    assert_eq!(live["Test Tablet"]["private"], true);
    let row = write_device_frame("Test Tablet", "com.android.chrome", "CAT prep - quant", "Chrome", now(), b"\xff\xd8\xff\xe0fake-jpeg-bytes").unwrap();
    assert!(row["private"] == false && row["app"] == "android:com.android.chrome");
    let day = strftime("%Y-%m-%d");
    let fp = cfg().recall_root.join(&day).join(row["file"].as_str().unwrap());
    assert!(fp.exists() && fs::read(&fp).unwrap().starts_with(b"\xff\xd8"));
    assert!(!Path::new(&format!("{}.private", fp.display())).exists());
    let idx: Vec<Value> = fs::read_to_string(cfg().recall_root.join(&day).join("index.jsonl")).unwrap().lines().map(|l| serde_json::from_str(l).unwrap()).collect();
    assert!(idx[0]["device"] == "Test Tablet" && idx[0]["private"] == false);
    let row2 = write_device_frame("Test Tablet", "com.example.private", "private video", "Private", now(), b"\xff\xd8\xff\xe0more").unwrap();
    assert_eq!(row2["private"], true);
    assert!(Path::new(&format!("{}.private", cfg().recall_root.join(&day).join(row2["file"].as_str().unwrap()).display())).exists());
    assert_ne!(row2["file"], row["file"]);
}

pub fn web_pure() {
    for bad in ["file:///etc/passwd", "http://127.0.0.1:7790/", "http://localhost/", "http://192.168.1.1/", "ftp://x.com/"] {
        assert!(web::public_url(bad).is_err(), "SSRF guard let through {}", bad);
    }
    let mut rp = web::Readable::new();
    rp.feed("<html><title>T  x</title><nav>MENU</nav><script>bad()</script><body><p>Hello</p><p>World</p></body></html>");
    assert_eq!(rp.result(), ("T x".to_string(), "Hello\n\nWorld".to_string()));
}

pub fn merge() {
    let s = |ts: i64, x: f64| json!({"t": "pen", "ts": ts, "pts": [[x, 0, 0.5], [x + 5.0, 5, 0.5]]});
    let td = tmpdir("ink-st-merge-");
    let p = td.join("n.json");
    let (a, b, x) = (s(1, 1.0), s(2, 2.0), s(3, 3.0));
    let (d0, m) = put_note(&p, json!({"strokes": [a, x], "elements": [{"id": "e1", "v": 1}], "pages": 1}), None).unwrap();
    assert!(!m);
    let base = mtime(&p).unwrap();
    std::thread::sleep(std::time::Duration::from_millis(20));
    let (_, m) = put_note(&p, json!({"strokes": [a, x, s(9, 9.0)], "elements": [], "pages": 1}), Some(mtime(&p).unwrap())).unwrap();
    assert!(!m && read_json(&p).unwrap()["strokes"].as_array().unwrap().len() == 3);
    fs::write(&p, crate::pyjson::dumps(&d0)).unwrap();
    set_mtime(&p, std::time::UNIX_EPOCH + std::time::Duration::from_secs_f64(base));
    std::thread::sleep(std::time::Duration::from_millis(20));
    put_note(&p, json!({"strokes": [a, x, b], "elements": [{"id": "e1", "v": 1}, {"id": "e2"}], "pages": 2}), Some(base)).unwrap();
    let y = s(4, 4.0);
    let (out, m) = put_note(&p, json!({"strokes": [a, y], "elements": [{"id": "e1", "v": 5}], "pages": 1, "tpl": "t"}), Some(base)).unwrap();
    let ids: std::collections::HashSet<String> = out["strokes"].as_array().unwrap().iter().map(stroke_id).collect();
    let want: std::collections::HashSet<String> = [&a, &b, &y].iter().map(|v| stroke_id(v)).collect();
    assert!(m && ids == want, "{:?}", ids);
    let els: Vec<(String, Value)> = out["elements"].as_array().unwrap().iter().map(|e| (e["id"].as_str().unwrap().to_string(), e.get("v").cloned().unwrap_or(Value::Null))).collect();
    assert_eq!(els, vec![("e1".to_string(), json!(5)), ("e2".to_string(), Value::Null)]);
    assert!(out["pages"] == 2 && out["tpl"] == "t" && read_json(&p).unwrap() == out);
    let u = merge_notes(None, &json!({"strokes": [b]}), &json!({"strokes": [a]}));
    assert_eq!(u["strokes"].as_array().unwrap().iter().map(stroke_id).collect::<std::collections::HashSet<_>>(), [stroke_id(&a), stroke_id(&b)].into_iter().collect());
    assert_eq!(merge_notes(Some(&json!({"strokes": [a]})), &json!({"strokes": []}), &json!({"strokes": [a, b]}))["strokes"], json!([b]));
    let _ = fs::remove_dir_all(&td);
}

struct StubLlm;
impl crate::llm::Llm for StubLlm { fn complete(&self, _: &str, _: &[String], _: &str) -> (String, String) { ("**Hello.** Key formulas to remember: x squared.".into(), "mock".into()) } }

pub fn podcast() {
    use crate::podcast as pc;
    crate::llm::set_override(Some(std::sync::Arc::new(StubLlm)));
    let pj = cfg().root.join("selftest-pod").join("n.json");
    fs::create_dir_all(pj.parent().unwrap()).unwrap();
    fs::write(&pj, "{}").unwrap();
    fs::write(with_suffix(&pj, ".md"), "---\nx: 1\n---\nSome long enough transcript about quadratics.").unwrap();
    assert_eq!(pc::status(&pj, false, "auto", "female", false).unwrap()["status"], "none");
    pc::build(&pj, "auto", "female", &|script, out, _| { assert!(!script.contains('*') && !script.contains('#')); fs::write(out, b"m4a")?; Ok(()) });
    let r = pc::status(&pj, false, "auto", "female", false).unwrap();
    assert!(r["status"] == "ready" && r["url"].as_str().unwrap().starts_with("/api/podcast/audio"), "{:?}", r);
    fs::write(with_suffix(&pj, ".md"), "---\nx: 1\n---\nChanged transcript, long enough to count.").unwrap();
    assert_eq!(pc::status(&pj, false, "auto", "female", false).unwrap()["status"], "none");
    crate::llm::set_override(None);
    let _ = fs::remove_dir_all(pj.parent().unwrap());
}

pub fn elements() {
    let d = json!({"pages": 2, "elements": [{"type": "sticky", "y": 1500, "text": "Alpha Beta"}, {"type": "table", "y": 0, "tbl": {"cells": {"0,0": {"t": "cellword"}}}}, {"type": "image", "y": 0, "tex": "x^2+zzq"}]});
    assert!(element_snippet(&d, "beta", None).is_some() && element_snippet(&d, "cellword", None).is_some() && element_snippet(&d, "zzq", None).is_some() && element_snippet(&d, "nope", None).is_none());
    let es = element_strings(&d);
    assert!(es.contains(&(1, "Alpha Beta".to_string())) && es.contains(&(0, "cellword".to_string())));
}

pub fn http_req(port: u16, method: &str, path: &str, body: Option<&[u8]>, hdr: &[(&str, String)]) -> (u16, Vec<u8>, Vec<(String, String)>) {
    let mut s = std::net::TcpStream::connect(("127.0.0.1", port)).unwrap();
    let mut req = format!("{} {} HTTP/1.1\r\nHost: x\r\n", method, path);
    for (k, v) in hdr { req.push_str(&format!("{}: {}\r\n", k, v)); }
    if let Some(b) = body { req.push_str(&format!("Content-Length: {}\r\n", b.len())); }
    req.push_str("\r\n");
    s.write_all(req.as_bytes()).unwrap();
    if let Some(b) = body { s.write_all(b).unwrap(); }
    let mut raw = vec![];
    s.read_to_end(&mut raw).unwrap();
    let split = raw.windows(4).position(|w| w == b"\r\n\r\n").unwrap();
    let head = String::from_utf8_lossy(&raw[..split]).into_owned();
    let mut lines = head.lines();
    let code: u16 = lines.next().unwrap().split_whitespace().nth(1).unwrap().parse().unwrap();
    let hs = lines.filter_map(|l| l.split_once(": ")).map(|(a, b)| (a.to_lowercase(), b.to_string())).collect();
    (code, raw[split + 4..].to_vec(), hs)
}

pub fn transfers() {
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    std::thread::spawn(move || crate::http::serve(listener));
    let cd = cfg().root.join("selftest-chunk");
    let blob: Vec<u8> = (0..2_500_000u32).map(|i| (i.wrapping_mul(2654435761) >> 13) as u8).collect();
    let qs = "kind=pdf&f=selftest-chunk&n=big";
    let chunk = |a: usize, b: usize| http_req(port, "PUT", &format!("/api/upload?{}", qs), Some(&blob[a..b]), &[("X-Upload-Id", "t-1".into()), ("Content-Range", format!("bytes {}-{}/{}", a, b - 1, blob.len()))]);
    assert_eq!(chunk(0, 1_000_000).0, 200);
    let (_, body, _) = http_req(port, "GET", "/api/upload/status?id=t-1", None, &[]);
    assert_eq!(serde_json::from_slice::<Value>(&body).unwrap()["received"], 1_000_000);
    assert_eq!(chunk(0, 1_000_000).0, 409);
    assert_eq!(chunk(1_000_000, 2_000_000).0, 200);
    let (st, body, _) = chunk(2_000_000, blob.len());
    assert!(st == 200 && serde_json::from_slice::<Value>(&body).unwrap()["done"] == true);
    assert!(fs::read(cd.join("big.pdf")).unwrap() == blob && !cfg().uploads.join("t-1").exists());
    let (st, body, h) = http_req(port, "GET", "/api/pdf?f=selftest-chunk&n=big", None, &[("Range", "bytes=1000000-".into())]);
    assert!(st == 206 && body == blob[1_000_000..] && h.iter().any(|(k, v)| k == "content-range" && *v == format!("bytes 1000000-{}/{}", blob.len() - 1, blob.len())));
    let (st, body, _) = http_req(port, "GET", "/api/pdf?f=selftest-chunk&n=big", None, &[("Range", "bytes=5-9".into())]);
    assert!(st == 206 && body == blob[5..10]);
    assert_eq!(http_req(port, "GET", "/api/pdf?f=selftest-chunk&n=big", None, &[("Range", format!("bytes={}-", blob.len()))]).0, 416);
    assert!(http_req(port, "GET", "/api/pdf?f=selftest-chunk&n=big", None, &[]).1 == blob);
    let (_, _, h) = http_req(port, "HEAD", "/api/upload/status?id=nope", None, &[]);
    assert!(h.iter().any(|(k, v)| k == "x-received" && v == "0"));
    let _ = fs::remove_dir_all(&cd);
}

pub fn chat_images() {
    use base64::Engine;
    let jp = base64::engine::general_purpose::STANDARD.encode([&[0xffu8, 0xd8, 0xff, 0xe0][..], &[b'0'; 20][..]].concat());
    assert_eq!(crate::ocr::chat_images(Some(&json!([jp, jp, jp, jp]))).len(), 3);
    assert!(crate::ocr::chat_images(Some(&json!(["junk!!", 5]))).is_empty() && crate::ocr::chat_images(None).is_empty());
    let vis = |p: &str, im: &[(String, String)]| -> R<String> { Ok(format!("saw {} | {}", im.len(), &p[p.len().saturating_sub(40)..])) };
    let r = chat(None, &[json!({"role": "user", "text": "hi"})], false, Some(&json!([jp])), "tutor", "short", &vis).unwrap();
    assert!(r["md"].as_str().unwrap().starts_with("saw 1") && r["model"].as_str().unwrap().ends_with("vision"), "{:?}", r);
}

pub fn matcher() {
    let f = make_matcher(r"ab+c\d", true).unwrap();
    assert!(f("xxABBC7") == Some((2, 7)) && f("nothing").is_none());
    for bad in ["(", "(a+)+$", &"a".repeat(201)] { assert!(make_matcher(bad, true).is_err(), "accepted {}", &bad[..bad.len().min(10)]); }
    assert_eq!(make_matcher("hi", false).unwrap()("Say HI"), Some((4, 6)));
}

pub fn json() {
    use crate::pyjson::*;
    let v: Value = serde_json::from_str("{\"b\": 1.0, \"a\": [1, 2.5, 1e-7, 1e16, \"\u{e9}\\n\\u2028\\ud83d\\ude00\"], \"z\": null, \"t\": true}").unwrap();
    assert_eq!(dumps(&v), "{\"b\": 1.0, \"a\": [1, 2.5, 1e-07, 1e+16, \"\\u00e9\\n\\u2028\\ud83d\\ude00\"], \"z\": null, \"t\": true}");
    assert_eq!(dumps_sorted(&v), "{\"a\": [1, 2.5, 1e-07, 1e+16, \"\\u00e9\\n\\u2028\\ud83d\\ude00\"], \"b\": 1.0, \"t\": true, \"z\": null}");
    assert_eq!(dumps_compact(&json!({"a": [1, 2]})), r#"{"a":[1,2]}"#);
    assert_eq!(float_repr(100.0), "100.0");
    assert_eq!(float_repr(0.0001), "0.0001");
    assert_eq!(float_repr(0.00001), "1e-05");
    assert_eq!(float_repr(123456789012345680.0), "1.2345678901234568e+17");
    assert_eq!(stroke_id(&json!({"t": "pen", "ts": 1, "pts": [[1, 0, 0.5], [6, 5, 0.5]]})).len(), 16);
}

pub fn stream_framing() {
    // SSE framing: one `data: <json>` line + blank line per delta, nothing buffered
    let mut buf: Vec<u8> = vec![];
    crate::http::sse(&mut buf, &json!({"d": "he\"llo\nwörld"})).unwrap();
    crate::http::sse(&mut buf, &json!({"done": true, "md": "x"})).unwrap();
    let s = String::from_utf8(buf).unwrap();
    let evs: Vec<&str> = s.split("\n\n").filter(|e| !e.is_empty()).collect();
    assert_eq!(evs.len(), 2, "{:?}", s);
    assert!(evs.iter().all(|e| e.starts_with("data: ") && !e[6..].contains('\n')));
    let first: Value = serde_json::from_str(&evs[0][6..]).unwrap();
    assert_eq!(first["d"], "he\"llo\nwörld");
    let head = String::from_utf8(crate::http::stream_head()).unwrap();
    assert!(head.contains("text/event-stream") && !head.contains("Content-Length") && head.ends_with("\r\n\r\n"));
    // stub LLM streams as one delta; chat_finish keeps the old JSON shape
    struct Stub;
    impl crate::llm::Llm for Stub { fn complete(&self, _: &str, _: &[String], _: &str) -> (String, String) { ("answer [1] ok".into(), "stub".into()) } }
    crate::llm::set_override(Some(std::sync::Arc::new(Stub)));
    let mut got = String::new();
    let (t, src) = crate::llm::complete_stream("p", &[], "best", &mut |d| { got.push_str(d); true });
    crate::llm::set_override(None);
    assert_eq!((t.as_str(), src.as_str(), got.as_str()), ("answer [1] ok", "stub", "answer [1] ok"));
    let prep = crate::ocr::ChatPrep { prompt: String::new(), images: vec![], cites: vec![json!({"f": "A", "note": "n", "page": 2})], web: false, sources: vec![] };
    let fin = crate::ocr::chat_finish(&prep, &t, &src);
    assert_eq!(fin["md"], "answer [1] ok");
    assert_eq!(fin["citations"][0]["n"], 1);
    assert_eq!(fin["citations"][0]["page"], 2);
}

pub fn json_escape_fix() {
    let bad = r#"{"q":"solve \(x\) and \frac{1}{2}\n ok \{a\}"}"#;
    assert!(serde_json::from_str::<Value>(bad).is_err());
    let fixed: Value = serde_json::from_str(&crate::ocr::fix_json_escapes_pub(bad)).unwrap();
    assert!(fixed["q"].as_str().unwrap().contains(r"\(x\)") && fixed["q"].as_str().unwrap().contains(r"\{a\}"));
}
