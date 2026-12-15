//! To-do list shared by every Ink device (10 Dec 2026).
//! Stored next to the notes root, outside it, so it is never listed as a note:
//!   <parent of INK_ROOT>/todo.json  the list (source of truth)
//!   <parent of INK_ROOT>/todo.md    readable mirror for Claude / other tools
//! Item: {id, text, done, due ("YYYY-MM-DD" or ""), created, updated (ms), deleted}
//! POST merges by id: the copy with the larger `updated` wins, so offline edits on two devices both land.
//! Deleted items stay as tombstones (deleted: true) so a device that was offline can't bring them back.

use crate::cfg::cfg;
use crate::util::{read_json, write_atomic, R};
use serde_json::{json, Value};
use std::collections::BTreeMap;
use std::path::PathBuf;

fn dir() -> PathBuf { cfg().root.parent().map(|p| p.to_path_buf()).unwrap_or_else(|| cfg().root.clone()) }
fn file() -> PathBuf { dir().join("todo.json") }

fn load() -> Vec<Value> {
    read_json(&file()).ok().and_then(|v| v.get("items").and_then(|i| i.as_array()).cloned()).unwrap_or_default()
}

fn upd(v: &Value) -> i64 { v.get("updated").and_then(|u| u.as_i64()).unwrap_or(0) }

pub fn get() -> Value { json!({ "items": load() }) }

pub fn merge(body: &Value) -> R<Value> {
    let mut by: BTreeMap<String, Value> = BTreeMap::new();
    for it in load() { if let Some(id) = it.get("id").and_then(|i| i.as_str()) { by.insert(id.to_string(), it.clone()); } }
    for it in body.get("items").and_then(|i| i.as_array()).cloned().unwrap_or_default() {
        let Some(id) = it.get("id").and_then(|i| i.as_str()).map(|s| s.to_string()) else { continue };
        let keep_new = by.get(&id).map(|old| upd(&it) > upd(old)).unwrap_or(true);
        if keep_new { by.insert(id, it); }
    }
    let mut items: Vec<Value> = by.into_values().collect();
    items.sort_by_key(|v| v.get("created").and_then(|c| c.as_i64()).unwrap_or(0));
    let out = json!({ "items": items });
    write_atomic(&file(), serde_json::to_string_pretty(&out)?.as_bytes(), ".tmp")?;
    write_atomic(&dir().join("todo.md"), markdown(&items).as_bytes(), ".tmp")?;
    Ok(out)
}

fn markdown(items: &[Value]) -> String {
    let mut s = String::from("# To-do\n\nFrom the Ink app (phone and tablet). Edit there; this file is rewritten on every change.\n\n");
    let live: Vec<&Value> = items.iter().filter(|v| !v.get("deleted").and_then(|d| d.as_bool()).unwrap_or(false)).collect();
    for done in [false, true] {
        let part: Vec<&&Value> = live.iter().filter(|v| v.get("done").and_then(|d| d.as_bool()).unwrap_or(false) == done).collect();
        if part.is_empty() { continue; }
        if done { s.push_str("\n## Done\n\n"); }
        for v in part {
            let text = v.get("text").and_then(|t| t.as_str()).unwrap_or("").replace('\n', " ");
            let due = v.get("due").and_then(|d| d.as_str()).unwrap_or("");
            s.push_str(&format!("- [{}] {}{}\n", if done { "x" } else { " " }, text, if due.is_empty() { String::new() } else { format!(" (due {due})") }));
        }
    }
    s
}

#[cfg(test)]
mod t {
    use super::*;
    #[test]
    fn newer_wins_and_tombstones_stay() {
        let a = json!({"id": "1", "text": "old", "updated": 5, "created": 1});
        let b = json!({"id": "1", "text": "new", "updated": 9, "created": 1});
        let mut by: BTreeMap<String, Value> = BTreeMap::new();
        by.insert("1".into(), a.clone());
        for it in [b.clone(), a.clone()] { if upd(&it) > upd(by.get("1").unwrap()) { by.insert("1".into(), it); } }
        assert_eq!(by["1"]["text"], "new");
        let md = markdown(&[json!({"id": "2", "text": "gone", "deleted": true}), json!({"id": "3", "text": "milk", "done": true})]);
        assert!(!md.contains("gone") && md.contains("- [x] milk"));
    }
}
