//! Spoken revision summary: LLM script -> Piper -> ffmpeg m4a.
use crate::cfg::cfg;
use crate::llm;
use crate::pyjson::*;
use crate::util::*;
use serde_json::Value;
use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard, OnceLock};

const PROMPT: &str = "Write a spoken revision summary (@LEN@) of the student's handwritten notes below, for a CAT exam aspirant listening on the go. Plain sentences only: no markdown, no bullet symbols, no headings, no LaTeX. Read maths aloud naturally (say 'x squared plus two x', 'a over b'). Explain the key ideas, then end with 'Key formulas to remember' and repeat each important formula once, spoken aloud. Output only the script.\n\nNOTES:\n";

pub fn jobs() -> MutexGuard<'static, HashMap<String, String>> {
    static J: OnceLock<Mutex<HashMap<String, String>>> = OnceLock::new();
    J.get_or_init(|| Mutex::new(HashMap::new())).lock().unwrap_or_else(|e| e.into_inner())
}
pub fn piper() -> PathBuf { cfg().fg.join(".venv/bin/piper") }
pub fn voice_path(v: &str) -> Option<PathBuf> {
    match v { "female" => Some(cfg().fg.join("models/tts/en_US-amy-medium.onnx")), "male" => Some(cfg().fg.join("models/tts/en_US-hfc_male-medium.onnx")), _ => None }
}
pub fn voices() -> Vec<&'static str> { ["female", "male"].into_iter().filter(|v| voice_path(v).map(|p| p.exists()).unwrap_or(false)).collect() }
fn len_desc(l: &str) -> Option<&'static str> {
    match l { "short" => Some("about 200 words, 1-2 minutes aloud"), "medium" => Some("about 400 words, 2-4 minutes aloud"), "long" => Some("about 800 words, 5-8 minutes aloud"), _ => None }
}
pub fn opts(length: &str, voice: &str) -> (String, String) {
    (if len_desc(length).is_some() { length } else { "auto" }.to_string(), if voice_path(voice).map(|p| p.exists()).unwrap_or(false) { voice } else { "female" }.to_string())
}
pub fn paths(js: &Path, length: &str, voice: &str) -> (String, PathBuf, PathBuf) {
    use sha1::{Digest, Sha1};
    let md = with_suffix(js, ".md");
    let text = if md.exists() { read_text_ignore(&md).unwrap_or_default() } else { String::new() };
    let (l, v) = opts(length, voice);
    let extra = if (l.as_str(), v.as_str()) == ("auto", "female") { String::new() } else { format!("\0{}|{}", l, v) };
    let h: String = Sha1::digest(format!("{}{}", text, extra).as_bytes()).iter().map(|b| format!("{:02x}", b)).collect::<String>()[..12].to_string();
    let st = stem(js);
    (text, with_name(js, &format!("{}.podcast.m4a", st)), with_name(js, &format!("{}.podcast.{}.hash", st, h)))
}

pub fn tts(script: &str, out: &Path, model: Option<&Path>) -> R<()> {
    let wav = with_suffix(out, ".wav");
    let m = model.map(|p| p.to_path_buf()).or_else(|| voice_path("female")).unwrap();
    let r = (|| -> R<()> {
        let a = run_cmd(std::process::Command::new(piper()).arg("-m").arg(&m).arg("-f").arg(&wav), Some(script.as_bytes()), 600.0);
        if a.map(|a| a.code != 0).unwrap_or(true) { return Err(Err::X("piper failed".into())); }
        let b = run_cmd(std::process::Command::new("ffmpeg").args(["-y", "-loglevel", "error", "-i"]).arg(&wav).args(["-c:a", "aac", "-b:a", "64k"]).arg(out), None, 300.0);
        if b.map(|b| b.code != 0).unwrap_or(true) { return Err(Err::X("ffmpeg failed".into())); }
        Ok(())
    })();
    let _ = fs::remove_file(&wav);
    r
}

pub type TtsFn<'a> = &'a dyn Fn(&str, &Path, Option<&Path>) -> R<()>;

pub fn build(js: &Path, length: &str, voice: &str, tts_fn: TtsFn) {
    let key = format!("{}/{}", folder_of(js), stem(js));
    let r = (|| -> R<()> {
        let (length, voice) = opts(length, voice);
        let (text, m4a, stamp) = paths(js, &length, &voice);
        let body = strip_embeds(body_after_fm(&text));
        if body.chars().count() < 20 { return verr("note has no transcript yet"); }
        let prompt = PROMPT.replace("@LEN@", len_desc(&length).unwrap_or("about 400 words, 2-4 minutes aloud")) + &body.chars().take(20000).collect::<String>();
        let (script, _) = llm::complete(&prompt, &[], "best");
        let script = regex::Regex::new(r"[*#`_>|]+").unwrap().replace_all(&script, "").trim().to_string();
        let tmp = with_name(&m4a, &format!("{}.tmp.m4a", stem(&m4a)));
        if voice == "female" { tts_fn(&script, &tmp, None)?; } else { tts_fn(&script, &tmp, voice_path(&voice).as_deref())?; }
        let prefix = format!("{}.podcast.", stem(js));
        if let Ok(rd) = fs::read_dir(js.parent().unwrap()) {
            for e in rd.flatten() { let n = fname(&e.path()); if n.starts_with(&prefix) && n.ends_with(".hash") { let _ = fs::remove_file(e.path()); } }
        }
        fs::rename(&tmp, &m4a)?;
        fs::write(&stamp, "")?;
        jobs().remove(&key);
        Ok(())
    })();
    if let Err(e) = r { jobs().insert(key, format!("error: {}", e.to_string().chars().take(200).collect::<String>())); }
}

pub fn status(js: &Path, start: bool, length: &str, voice: &str, regen: bool) -> R<Value> {
    let key = format!("{}/{}", folder_of(js), stem(js));
    if !with_suffix(js, ".md").exists() { return verr("no transcript yet — open the note once so it transcribes"); }
    let (_, m4a, stamp) = paths(js, length, voice);
    if regen && start && jobs().get(&key).map(|s| s.as_str()) != Some("running") { let _ = fs::remove_file(&stamp); }
    if m4a.exists() && stamp.exists() {
        return Ok(obj(vec![("status", "ready".into()), ("url", format!("/api/podcast/audio?f={}&n={}", quote(&folder_of(js)), quote(&stem(js))).into())]));
    }
    let st = jobs().get(&key).cloned();
    if st.as_deref() == Some("running") { return Ok(obj(vec![("status", "running".into())])); }
    if let (Some(st), false) = (&st, start) { return Ok(obj(vec![("status", "error".into()), ("error", st.chars().skip(7).collect::<String>().into())])); }
    if !start { return Ok(obj(vec![("status", "none".into())])); }
    jobs().insert(key, "running".into());
    let (js, l, v) = (js.to_path_buf(), length.to_string(), voice.to_string());
    std::thread::spawn(move || build(&js, &l, &v, &|s, o, m| tts(s, o, m)));
    Ok(obj(vec![("status", "running".into())]))
}
