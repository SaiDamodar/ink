//! Python-compatible json.dumps (ensure_ascii, default or compact separators, optional sort_keys, float repr).
use serde_json::{Map, Number, Value};

pub fn float_repr(f: f64) -> String {
    if f.is_nan() { return "NaN".into(); }
    if f.is_infinite() { return if f > 0.0 { "Infinity".into() } else { "-Infinity".into() }; }
    if f == 0.0 { return if f.is_sign_negative() { "-0.0".into() } else { "0.0".into() }; }
    let e = format!("{:e}", f); // shortest round-trip digits, e.g. 1.5e-5
    let (mant, exp) = e.split_once('e').unwrap();
    let exp: i32 = exp.parse().unwrap();
    if (-4..16).contains(&exp) {
        let s = format!("{}", f);
        if s.contains('.') { s } else { format!("{}.0", s) }
    } else {
        let sign = if exp < 0 { '-' } else { '+' };
        format!("{}e{}{:02}", mant, sign, exp.abs())
    }
}

pub fn num_repr(n: &Number) -> String {
    if let Some(i) = n.as_i64() { i.to_string() }
    else if let Some(u) = n.as_u64() { u.to_string() }
    else { float_repr(n.as_f64().unwrap_or(0.0)) }
}

pub fn esc(s: &str, out: &mut String) {
    out.push('"');
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            '\u{8}' => out.push_str("\\b"),
            '\u{c}' => out.push_str("\\f"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c if (c as u32) < 0x7f || c as u32 == 0x7f => out.push(c),
            c => {
                let mut b = [0u16; 2];
                for u in c.encode_utf16(&mut b) { out.push_str(&format!("\\u{:04x}", u)); }
            }
        }
    }
    out.push('"');
}

fn w(v: &Value, compact: bool, sort: bool, indent: Option<usize>, lvl: usize, out: &mut String) {
    let (isep, ksep) = if compact { (",", ":") } else { (", ", ": ") };
    match v {
        Value::Null => out.push_str("null"),
        Value::Bool(b) => out.push_str(if *b { "true" } else { "false" }),
        Value::Number(n) => out.push_str(&num_repr(n)),
        Value::String(s) => esc(s, out),
        Value::Array(a) => {
            if a.is_empty() { out.push_str("[]"); return; }
            out.push('[');
            for (i, x) in a.iter().enumerate() {
                if let Some(n) = indent { if i > 0 { out.push(','); } out.push('\n'); out.push_str(&" ".repeat(n * (lvl + 1))); }
                else if i > 0 { out.push_str(isep); }
                w(x, compact, sort, indent, lvl + 1, out);
            }
            if let Some(n) = indent { out.push('\n'); out.push_str(&" ".repeat(n * lvl)); }
            out.push(']');
        }
        Value::Object(m) => {
            if m.is_empty() { out.push_str("{}"); return; }
            out.push('{');
            let mut items: Vec<(&String, &Value)> = m.iter().collect();
            if sort { items.sort_by(|a, b| a.0.encode_utf16().cmp(b.0.encode_utf16())); }
            for (i, (k, x)) in items.into_iter().enumerate() {
                if let Some(n) = indent { if i > 0 { out.push(','); } out.push('\n'); out.push_str(&" ".repeat(n * (lvl + 1))); }
                else if i > 0 { out.push_str(isep); }
                esc(k, out);
                out.push_str(if indent.is_some() { ": " } else { ksep });
                w(x, compact, sort, indent, lvl + 1, out);
            }
            if let Some(n) = indent { out.push('\n'); out.push_str(&" ".repeat(n * lvl)); }
            out.push('}');
        }
    }
}

/// json.dumps(v)
pub fn dumps(v: &Value) -> String { let mut s = String::new(); w(v, false, false, None, 0, &mut s); s }
/// json.dumps(v, separators=(",", ":"))
pub fn dumps_compact(v: &Value) -> String { let mut s = String::new(); w(v, true, false, None, 0, &mut s); s }
/// json.dumps(v, sort_keys=True)
pub fn dumps_sorted(v: &Value) -> String { let mut s = String::new(); w(v, false, true, None, 0, &mut s); s }
/// json.dumps(v, indent=n)
pub fn dumps_indent(v: &Value, n: usize) -> String { let mut s = String::new(); w(v, false, false, Some(n), 0, &mut s); s }

pub fn obj(items: Vec<(&str, Value)>) -> Value {
    let mut m = Map::new();
    for (k, v) in items { m.insert(k.to_string(), v); }
    Value::Object(m)
}
