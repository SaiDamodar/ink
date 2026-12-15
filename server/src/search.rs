//! make_matcher / ocr_snippet / element_snippet / element_strings
use crate::cfg::PAGE_H;
use crate::util::*;
use serde_json::Value;
use std::sync::OnceLock;
use std::time::Instant;

pub type Find = Box<dyn Fn(&str) -> Option<(usize, usize)> + Send + Sync>;

/// Returns find(text) -> (start, end) in characters. Plain: case-insensitive substring (q lowercased by caller).
/// Regex: IGNORECASE, len<=200, nested quantifiers rejected, 400-char windows with a time budget.
pub fn make_matcher(q: &str, regex: bool) -> R<Find> {
    if !regex {
        let q = q.to_string();
        return Ok(Box::new(move |text: &str| {
            let low = text.to_lowercase();
            low.find(&q).map(|i| { let s = low[..i].chars().count(); (s, s + q.chars().count()) })
        }));
    }
    if q.chars().count() > 200 { return verr("pattern too long (max 200 chars)"); }
    static NESTED: OnceLock<regex::Regex> = OnceLock::new();
    let nested = NESTED.get_or_init(|| regex::Regex::new(r"[+*}]\)?[+*{]|\([^)]*[+*][^)]*\)[+*{]").unwrap());
    if nested.is_match(q) { return verr("pattern rejected: nested quantifiers can hang the search"); }
    let rx = fancy_regex::RegexBuilder::new(&format!("(?i){}", q)).build().map_err(|e| Err::V(format!("invalid regex: {}", e)))?;
    Ok(Box::new(move |text: &str| {
        let t0 = Instant::now();
        let chars: Vec<char> = text.chars().collect();
        let mut a = 0usize;
        while a < chars.len() {
            let win: String = chars[a..(a + 500).min(chars.len())].iter().collect();
            if let Ok(Some(m)) = rx.find(&win) {
                if m.end() > m.start() {
                    let s = win[..m.start()].chars().count();
                    let e = win[..m.end()].chars().count();
                    return Some((a + s, a + e));
                }
            }
            if t0.elapsed().as_secs_f64() > 0.05 { return None; }
            a += 400;
        }
        None
    }))
}

pub fn ocr_snippet(doc: &Value, q: &str, find: Option<&Find>) -> Option<String> {
    let own;
    let find = match find { Some(f) => f, None => { own = make_matcher(q, false).ok()?; &own } };
    for entry in doc.get("ocr").and_then(|v| v.as_array()).map(|a| a.as_slice()).unwrap_or(&[]) {
        let text = entry.get("text").and_then(|t| t.as_str()).unwrap_or("");
        if let Some(m) = find(text) { return Some(snippet_at(text, m.0)); }
    }
    None
}

pub fn element_strings(doc: &Value) -> Vec<(i64, String)> {
    let mut out = vec![];
    let pages = as_i(doc.get("pages"), 1);
    for el in doc.get("elements").and_then(|v| v.as_array()).map(|a| a.as_slice()).unwrap_or(&[]) {
        if !el.is_object() { continue; }
        let pg = ((fnum(el.get("y"), 0.0) / PAGE_H).floor() as i64).min(pages - 1).max(0);
        let ty = el.get("type").and_then(|t| t.as_str());
        let mut parts: Vec<String> = vec![];
        parts.push(if matches!(ty, Some("text") | Some("sticky")) { el.get("text").and_then(|t| t.as_str()).unwrap_or("").to_string() } else { String::new() });
        parts.push(el.get("tex").and_then(|t| t.as_str()).unwrap_or("").to_string());
        if let Some(cells) = el.get("tbl").and_then(|t| t.get("cells")).and_then(|c| c.as_object()) {
            for c in cells.values() { if c.is_object() { parts.push(c.get("t").and_then(|t| t.as_str()).unwrap_or("").to_string()); } }
        }
        for t in parts { let t = t.trim().to_string(); if !t.is_empty() { out.push((pg, t)); } }
    }
    out
}

pub fn element_snippet(doc: &Value, q: &str, find: Option<&Find>) -> Option<String> {
    let own;
    let find = match find { Some(f) => f, None => { own = make_matcher(q, false).ok()?; &own } };
    for (_, t) in element_strings(doc) {
        if let Some(m) = find(&t) { return Some(snippet_at(&t, m.0)); }
    }
    None
}
