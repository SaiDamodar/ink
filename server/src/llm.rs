//! Free-tier LLM ladder: Groq, Gemini, a local OpenAI-compatible router (OmniRoute), then a slow tail. Keys come from an env file.
//! Same provider order, same env keys, same quota state file + flock sidecar.
use crate::pyjson::*;
use crate::util::*;
use base64::Engine;
use serde_json::{Map, Value};
use std::collections::BTreeMap;
use std::fs;
use std::path::PathBuf;
use std::time::Duration;

const TIMEOUT: u64 = 30;
const FAST_TIMEOUT: u64 = 25;
const GEMINI_TIMEOUT: u64 = 20;
const OMNI_TIMEOUT: u64 = 45;
const GROQ_URL: &str = "https://api.groq.com/openai/v1/chat/completions";
const GROQ_MODEL: &str = "openai/gpt-oss-120b";
const GEMINI_OAI: &str = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions";
const OMNI_URL_DEFAULT: &str = "http://127.0.0.1:20128/v1/chat/completions";
/// Any OpenAI-compatible chat endpoint; override with INK_OMNI_URL.
pub fn omni_url() -> String { std::env::var("INK_OMNI_URL").ok().filter(|v| !v.is_empty()).unwrap_or_else(|| OMNI_URL_DEFAULT.to_string()) }
const RPM_COOLDOWN_S: i64 = 90;
const GEMINI_TEXT: [(&str, i64); 3] = [("gemini-3.1-flash-lite", 500), ("gemma-4-31b-it", 14400), ("gemini-3.5-flash", 20)];
const GEMINI_VISION: [(&str, i64); 3] = [("gemini-3.1-flash-lite", 500), ("gemini-3.5-flash", 20), ("gemma-4-31b-it", 14400)];
const OR_PREFER: [&str; 3] = ["nvidia/nemotron-3-ultra-550b-a55b:free", "z-ai/glm-5.2:free", "openai/gpt-oss-20b:free"];

fn home() -> PathBuf { crate::cfg::cfg().home.clone() }
/// KEY=value file holding provider API keys (see docs/CONFIG.md). Process env overrides it.
pub fn env_path() -> PathBuf {
    match std::env::var("FREELLM_ENV") { Ok(v) if !v.is_empty() => PathBuf::from(v), _ => crate::cfg::envp_pub("INK_CONFIG", home().join(".config/ink")).join("ink.env") }
}
fn state_path() -> PathBuf {
    match std::env::var("INK_FREELLM_STATE") { Ok(v) if !v.is_empty() => PathBuf::from(v), _ => home().join(".local/state/freellm/state.json") }
}

pub fn load_env() -> BTreeMap<String, String> {
    let rx = regex::Regex::new(r#"^(?:export\s+)?([A-Z_0-9]+)\s*=\s*["']?([^"'\s]+)"#).unwrap();
    let mut env = BTreeMap::new();
    if let Ok(t) = fs::read_to_string(env_path()) {
        for line in t.lines() {
            if let Some(c) = rx.captures(line.trim()) { env.insert(c[1].to_string(), c[2].to_string()); }
        }
    }
    for (k, v) in std::env::vars() {
        if k.chars().any(|c| c.is_alphabetic()) && !k.chars().any(|c| c.is_lowercase()) { env.insert(k, v); }
    }
    env
}

fn pt_today() -> String { (chrono::Utc::now() - chrono::Duration::hours(8)).format("%Y-%m-%d").to_string() }

struct State { fh: fs::File, path: PathBuf, data: Map<String, Value> }
impl State {
    fn open() -> State {
        use std::os::unix::io::AsRawFd;
        let path = state_path();
        let _ = fs::create_dir_all(path.parent().unwrap());
        let fh = fs::OpenOptions::new().append(true).read(true).create(true).open(with_suffix(&path, ".lock")).expect("freellm lock");
        unsafe { libc::flock(fh.as_raw_fd(), libc::LOCK_EX); }
        let mut data: Map<String, Value> = fs::read_to_string(&path).ok().and_then(|t| serde_json::from_str::<Value>(&t).ok()).and_then(|v| v.as_object().cloned()).unwrap_or_default();
        if data.get("day").and_then(|v| v.as_str()) != Some(&pt_today()) {
            data = Map::new();
            data.insert("day".into(), pt_today().into());
            data.insert("counts".into(), Value::Object(Map::new()));
            data.insert("cooldown".into(), Value::Object(Map::new()));
        }
        data.entry("counts").or_insert(Value::Object(Map::new()));
        data.entry("cooldown").or_insert(Value::Object(Map::new()));
        State { fh, path, data }
    }
    fn counts(&mut self) -> &mut Map<String, Value> { self.data.get_mut("counts").unwrap().as_object_mut().unwrap() }
    fn cooldown(&mut self) -> &mut Map<String, Value> { self.data.get_mut("cooldown").unwrap().as_object_mut().unwrap() }
    fn usable(&mut self, tag: &str, model: &str, rpd: i64) -> bool {
        let k = format!("{}:{}", tag, model);
        if let Some(Value::String(cd)) = self.cooldown().get(&k) {
            if let Ok(t) = chrono::NaiveDateTime::parse_from_str(cd, "%Y-%m-%dT%H:%M:%S%.f") {
                if t > chrono::Local::now().naive_local() { return false; }
            }
        }
        self.counts().get(&k).and_then(|v| v.as_i64()).unwrap_or(0) < rpd
    }
    fn spend(&mut self, tag: &str, model: &str) {
        let k = format!("{}:{}", tag, model);
        let n = self.counts().get(&k).and_then(|v| v.as_i64()).unwrap_or(0) + 1;
        self.counts().insert(k, n.into());
    }
    fn bench(&mut self, tag: &str, model: &str, secs: i64) {
        let until = chrono::Local::now().naive_local() + chrono::Duration::seconds(secs);
        self.cooldown().insert(format!("{}:{}", tag, model), until.format("%Y-%m-%dT%H:%M:%S%.6f").to_string().into());
    }
}
impl Drop for State {
    fn drop(&mut self) {
        use std::os::unix::io::AsRawFd;
        let tmp = with_suffix(&self.path, ".tmp");
        if fs::write(&tmp, dumps(&Value::Object(self.data.clone()))).is_ok() { let _ = fs::rename(&tmp, &self.path); }
        unsafe { libc::flock(self.fh.as_raw_fd(), libc::LOCK_UN); }
    }
}

/// One shared agent: keep-alive pool across requests (no TLS handshake per call), 4 s connect cap so a dead host fails over fast.
pub fn agent() -> ureq::Agent {
    static A: std::sync::OnceLock<ureq::Agent> = std::sync::OnceLock::new();
    A.get_or_init(|| ureq::AgentBuilder::new().redirects(5).timeout_connect(Duration::from_secs(4)).max_idle_connections(16).max_idle_connections_per_host(4).build()).clone()
}

/// Streaming agent: no overall deadline (an answer may run long) but a 12 s silence cap, so a hung provider fails over fast.
fn stream_agent() -> ureq::Agent {
    static A: std::sync::OnceLock<ureq::Agent> = std::sync::OnceLock::new();
    A.get_or_init(|| ureq::AgentBuilder::new().timeout_connect(Duration::from_secs(4)).timeout_read(Duration::from_secs(12)).max_idle_connections(8).build()).clone()
}

/// In-memory provider health: a provider that errored / 429'd is skipped until its cool-down ends.
fn bench_map() -> std::sync::MutexGuard<'static, std::collections::HashMap<String, std::time::Instant>> {
    static M: std::sync::OnceLock<Mutex<std::collections::HashMap<String, std::time::Instant>>> = std::sync::OnceLock::new();
    M.get_or_init(|| Mutex::new(std::collections::HashMap::new())).lock().unwrap_or_else(|e| e.into_inner())
}
fn benched(tag: &str) -> bool { bench_map().get(tag).map(|t| *t > std::time::Instant::now()).unwrap_or(false) }
fn bench_for(tag: &str, code: u16) {
    let secs = match code { 401 | 402 | 403 | 404 => 1800, 429 => 60, _ => 30 };
    bench_map().insert(tag.to_string(), std::time::Instant::now() + Duration::from_secs(secs));
}
/// test hook / manual reset
#[allow(dead_code)]
pub fn unbench_all() { bench_map().clear(); }

fn mime_of(p: &str) -> &'static str { if p.to_lowercase().ends_with(".png") { "image/png" } else { "image/jpeg" } }
fn b64(b: &[u8]) -> String { base64::engine::general_purpose::STANDARD.encode(b) }

fn chat_body(model: &str, prompt: &str, images: &[String], stream: bool, extra_body: &[(&str, Value)]) -> Option<String> {
    let content = if images.is_empty() { Value::String(prompt.to_string()) } else {
        let mut parts = vec![obj(vec![("type", "text".into()), ("text", prompt.into())])];
        for p in images {
            let b = fs::read(p).ok()?;
            parts.push(obj(vec![("type", "image_url".into()), ("image_url", obj(vec![("url", format!("data:{};base64,{}", mime_of(p), b64(&b)).into())]))]));
        }
        Value::Array(parts)
    };
    let mut items = vec![("model", Value::from(model)), ("max_tokens", 1024.into()), ("stream", stream.into()),
        ("messages", Value::Array(vec![obj(vec![("role", "user".into()), ("content", content)])]))];
    for (k, v) in extra_body { items.push((k, v.clone())); }
    Some(dumps(&obj(items)))
}

/// Err(code): HTTP status, or 0 for transport / parse / empty.
fn openai_chat_res(url: &str, key: &str, model: &str, prompt: &str, extra: &[(&str, &str)], extra_body: &[(&str, Value)], images: &[String], timeout: u64) -> Result<String, u16> {
    let body = chat_body(model, prompt, images, false, extra_body).ok_or(0u16)?;
    let mut req = agent().post(url).timeout(Duration::from_secs(timeout)).set("Content-Type", "application/json").set("Authorization", &format!("Bearer {}", key));
    for (k, v) in extra { req = req.set(k, v); }
    let resp = req.send_string(&body).map_err(|e| match e { ureq::Error::Status(c, _) => c, _ => 0 })?;
    let d: Value = serde_json::from_str(&resp.into_string().map_err(|_| 0u16)?).map_err(|_| 0u16)?;
    let t = d.get("choices").and_then(|c| c.get(0)).and_then(|c| c.get("message")).and_then(|c| c.get("content")).and_then(|c| c.as_str()).unwrap_or("").trim().to_string();
    if t.is_empty() { Err(0) } else { Ok(t) }
}

/// `tag` names the provider for the cool-down map; a benched provider is skipped without a network call.
fn openai_chat(tag: &str, url: &str, key: &str, model: &str, prompt: &str, extra: &[(&str, &str)], extra_body: &[(&str, Value)], images: &[String], timeout: u64) -> Option<String> {
    if benched(tag) { return None; }
    match openai_chat_res(url, key, model, prompt, extra, extra_body, images, timeout) {
        Ok(t) => Some(t),
        Err(c) => { bench_for(tag, c); None }
    }
}

/// Streaming chat (OpenAI-compatible `stream: true`). Calls `on_delta` per content delta; returning false aborts.
/// Ok(full text) | Err(code, emitted_any).
fn openai_stream(url: &str, key: &str, model: &str, prompt: &str, extra: &[(&str, &str)], extra_body: &[(&str, Value)], images: &[String], timeout: u64, on_delta: &mut dyn FnMut(&str) -> bool) -> Result<String, (u16, bool)> {
    let body = chat_body(model, prompt, images, true, extra_body).ok_or((0u16, false))?;
    let _ = timeout;
    let mut req = stream_agent().post(url).set("Content-Type", "application/json").set("Accept", "text/event-stream").set("Authorization", &format!("Bearer {}", key));
    for (k, v) in extra { req = req.set(k, v); }
    let resp = req.send_string(&body).map_err(|e| (match e { ureq::Error::Status(c, _) => c, _ => 0 }, false))?;
    use std::io::BufRead;
    let rd = std::io::BufReader::new(resp.into_reader());
    let (mut full, mut any) = (String::new(), false);
    for line in rd.lines() {
        let Ok(line) = line else { return if any { Ok(full) } else { Err((0, false)) } };
        let Some(data) = line.strip_prefix("data:") else { continue };
        let data = data.trim();
        if data == "[DONE]" { break; }
        let Ok(v) = serde_json::from_str::<Value>(data) else { continue };
        if let Some(e) = v.get("error") { let _ = e; return if any { Ok(full) } else { Err((0, false)) }; }
        let Some(d) = v.get("choices").and_then(|c| c.get(0)).and_then(|c| c.get("delta")).and_then(|d| d.get("content")).and_then(|c| c.as_str()) else { continue };
        if d.is_empty() { continue; }
        full.push_str(d);
        any = true;
        if !on_delta(d) { return Ok(full); }
    }
    if full.trim().is_empty() { Err((0, false)) } else { Ok(full) }
}

pub struct FreeLLM {
    pub env: BTreeMap<String, String>,
    gemini_keys: Vec<(String, String)>,
}

impl FreeLLM {
    pub fn new() -> FreeLLM {
        let env = load_env();
        let rx = regex::Regex::new(r"^GEMINI_API_KEY\w*$").unwrap();
        let gemini_keys = env.iter().filter(|(k, _)| rx.is_match(k)).map(|(k, v)| {
            let t = k.strip_prefix("GEMINI_API_KEY").unwrap_or(k).trim_matches('_');
            (if t.is_empty() { "1".to_string() } else { t.to_string() }, v.clone())
        }).collect();
        FreeLLM { env, gemini_keys }
    }
    pub fn key(&self, k: &str) -> Option<&String> { self.env.get(k).filter(|v| !v.is_empty()) }

    fn gemini(&self, prompt: &str, images: &[String], models: &[(String, i64)]) -> Option<(String, String)> {
        let mut parts = vec![];
        for p in images {
            let b = fs::read(p).ok()?;
            parts.push(obj(vec![("inline_data", obj(vec![("mime_type", "image/jpeg".into()), ("data", b64(&b).into())]))]));
        }
        parts.push(obj(vec![("text", prompt.into())]));
        for (model, rpd) in models {
            let mut payload = Map::new();
            payload.insert("contents".into(), Value::Array(vec![obj(vec![("parts", Value::Array(parts.clone()))])]));
            if model.starts_with("gemini") {
                payload.insert("generationConfig".into(), obj(vec![("thinkingConfig", obj(vec![("thinkingBudget", 0.into())]))]));
            }
            let body = dumps(&Value::Object(payload));
            for (tag, key) in &self.gemini_keys {
                {
                    let mut st = State::open();
                    if !st.usable(tag, model, *rpd) { continue; }
                    st.spend(tag, model);
                }
                let url = format!("https://generativelanguage.googleapis.com/v1beta/models/{}:generateContent", model);
                let r = agent().post(&url).timeout(Duration::from_secs(GEMINI_TIMEOUT)).set("Content-Type", "application/json").set("x-goog-api-key", key).send_string(&body);
                match r {
                    Ok(resp) => {
                        let Ok(txt) = resp.into_string() else { continue };
                        let Ok(d) = serde_json::from_str::<Value>(&txt) else { continue };
                        let parts = d.get("candidates").and_then(|c| c.get(0)).and_then(|c| c.get("content")).and_then(|c| c.get("parts")).and_then(|p| p.as_array()).cloned().unwrap_or_default();
                        let text = parts.iter().filter_map(|p| p.get("text").and_then(|t| t.as_str()).map(|s| s.to_string()).or_else(|| if p.is_object() { Some(String::new()) } else { None })).collect::<Vec<_>>().join(" ").trim().to_string();
                        if !text.is_empty() { return Some((text, format!("gemini:{}:key{}", model, tag))); }
                    }
                    Err(ureq::Error::Status(code, resp)) => {
                        if code == 429 {
                            let daily = resp.into_string().unwrap_or_default().contains("PerDay");
                            let mut st = State::open();
                            if daily { st.counts().insert(format!("{}:{}", tag, model), (*rpd).into()); } else { st.bench(tag, model, RPM_COOLDOWN_S); }
                            continue;
                        }
                        if code == 404 {
                            let mut st = State::open();
                            for (t, _) in &self.gemini_keys { st.counts().insert(format!("{}:{}", t, model), (*rpd).into()); }
                            break;
                        }
                        break;
                    }
                    Err(ureq::Error::Transport(_)) => return None,
                }
            }
        }
        None
    }

    fn omniroute(&self, prompt: &str, images: &[String]) -> Option<(String, String)> {
        let key = self.key("OMNIROUTE_API_KEY")?;
        let combo = if images.is_empty() { "freellm-text" } else { "freellm-vision" };
        let out = openai_chat("omniroute", &omni_url(), key, combo, prompt, &[], &[], images, OMNI_TIMEOUT)?;
        Some((out, format!("omniroute:{}", combo)))
    }
    fn groq(&self, prompt: &str) -> Option<(String, String)> {
        let key = self.key("GROQ_API_KEY")?;
        let out = openai_chat("groq", GROQ_URL, key, GROQ_MODEL, prompt, &[("User-Agent", "Mozilla/5.0")], &[("reasoning_effort", "low".into())], &[], FAST_TIMEOUT)?;
        Some((out, "groq:gpt-oss-120b".into()))
    }
    fn nim(&self, prompt: &str, images: &[String]) -> Option<(String, String)> {
        let key = self.key("NVIDIA_API_KEY")?;
        let model = if images.is_empty() { "meta/llama-3.1-8b-instruct" } else { "meta/llama-3.2-11b-vision-instruct" };
        let out = openai_chat("nim", "https://integrate.api.nvidia.com/v1/chat/completions", key, model, prompt, &[], &[], images, TIMEOUT)?;
        Some((out, format!("nim:{}", model.rsplit('/').next().unwrap())))
    }
    fn llm7(&self, prompt: &str, images: &[String]) -> Option<(String, String)> {
        let key = self.key("LLM7_API_KEY")?;
        let models: &[&str] = if images.is_empty() { &["deepseek-v3", "DeepSeek-V4-Flash-0731"] } else { &["gemini-3.1-flash-lite"] };
        for m in models {
            if let Some(out) = openai_chat("llm7", "https://api.llm7.io/v1/chat/completions", key, m, prompt, &[], &[], images, TIMEOUT) { return Some((out, format!("llm7:{}", m))); }
        }
        None
    }
    fn openrouter_models(&self, images: bool) -> Vec<String> {
        let cache = state_path().with_file_name("openrouter-free.json");
        let strs = |v: Option<&Value>| -> Vec<String> { v.and_then(|v| v.as_array()).map(|a| a.iter().filter_map(|x| x.as_str().map(String::from)).collect()).unwrap_or_default() };
        if let Some(c) = fs::read_to_string(&cache).ok().and_then(|t| serde_json::from_str::<Value>(&t).ok()) {
            if c.get("day").and_then(|d| d.as_str()) == Some(&pt_today()) { if let Some(l) = c.get(if images { "vision" } else { "text" }) { return strs(Some(l)); } }
        }
        let data = (|| -> Option<Vec<Value>> {
            let r = agent().get("https://openrouter.ai/api/v1/models").timeout(Duration::from_secs(TIMEOUT)).call().ok()?;
            let d: Value = serde_json::from_str(&r.into_string().ok()?).ok()?;
            d.get("data")?.as_array().cloned()
        })();
        let Some(data) = data else { return if images { vec![] } else { OR_PREFER.iter().map(|s| s.to_string()).collect() } };
        let mut free: Vec<&Value> = data.iter().filter(|m| m.get("id").and_then(|i| i.as_str()).map(|i| i.ends_with(":free")).unwrap_or(false)).collect();
        free.sort_by_key(|m| std::cmp::Reverse(m.get("context_length").and_then(|c| c.as_i64()).unwrap_or(0)));
        let mut out = Map::new();
        for (bucket, want_image) in [("text", false), ("vision", true)] {
            let ids: Vec<String> = free.iter().filter(|m| !want_image || m.get("architecture").and_then(|a| a.get("input_modalities")).and_then(|x| x.as_array()).map(|a| a.iter().any(|v| v.as_str() == Some("image"))).unwrap_or(false))
                .filter_map(|m| m.get("id").and_then(|i| i.as_str()).map(String::from)).collect();
            let mut picks: Vec<String> = OR_PREFER.iter().filter(|m| ids.contains(&m.to_string())).map(|s| s.to_string()).collect();
            picks.extend(ids.iter().filter(|m| !picks.contains(m)).cloned().collect::<Vec<_>>());
            out.insert(bucket.into(), Value::Array(picks.into_iter().map(Value::from).collect()));
        }
        let mut file = Map::new();
        file.insert("day".into(), pt_today().into());
        file.extend(out.clone());
        let _ = fs::create_dir_all(cache.parent().unwrap());
        let _ = fs::write(&cache, dumps(&Value::Object(file)));
        strs(out.get(if images { "vision" } else { "text" }))
    }
    fn openrouter(&self, prompt: &str) -> Option<(String, String)> {
        let key = self.key("OPEN_ROUTER_API_KEY")?;
        for m in self.openrouter_models(false).into_iter().take(3) {
            if let Some(out) = openai_chat("openrouter", "https://openrouter.ai/api/v1/chat/completions", key, &m, prompt, &[], &[], &[], TIMEOUT) {
                return Some((out, format!("openrouter:{}", m.strip_suffix(":free").unwrap_or(&m))));
            }
        }
        None
    }
    fn ollama(&self, prompt: &str) -> Option<(String, String)> {
        let body = obj(vec![("model", "phi4-mini".into()), ("prompt", prompt.into()), ("stream", false.into()), ("keep_alive", 0.into())]);
        let r = agent().post("http://127.0.0.1:11434/api/generate").timeout(Duration::from_secs(120)).set("Content-Type", "application/json").send_string(&dumps(&body)).ok()?;
        let d: Value = serde_json::from_str(&r.into_string().ok()?).ok()?;
        let out = d.get("response").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
        if out.is_empty() { None } else { Some((out, "ollama:phi4-mini".into())) }
    }

    /// Speed first: flash-lite leads. gemini-3.5-flash is 20 requests/day and routinely hangs 25-30 s, so it is the last resort
    /// even for quality "best" (the old BEST_ORDER put it first and was the main cause of 25 s+ answers).
    fn ladder(&self, images: bool, _quality: &str) -> Vec<(String, i64)> {
        (if images { &GEMINI_VISION } else { &GEMINI_TEXT }).iter().map(|(m, r)| (m.to_string(), *r)).collect()
    }

    /// Gemini through its OpenAI-compatible endpoint, streamed. Same keys / quota state as `gemini()`.
    fn gemini_stream(&self, prompt: &str, images: &[String], models: &[(String, i64)], on_delta: &mut dyn FnMut(&str) -> bool) -> Option<(String, String)> {
        if benched("gemini-stream") { return None; }
        for (model, rpd) in models {
            if !model.starts_with("gemini") { continue; }
            for (tag, key) in &self.gemini_keys {
                {
                    let mut st = State::open();
                    if !st.usable(tag, model, *rpd) { continue; }
                    st.spend(tag, model);
                }
                match openai_stream(GEMINI_OAI, key, model, prompt, &[], &[("reasoning_effort", "none".into())], images, FAST_TIMEOUT, on_delta) {
                    Ok(t) => return Some((t, format!("gemini:{}:key{}", model, tag))),
                    Err((429, _)) => { State::open().bench(tag, model, RPM_COOLDOWN_S); continue; }
                    Err((404, _)) => continue,
                    Err((0, _)) => { eprintln!("llm: gemini stream {} transport/empty error", model); bench_for("gemini-stream", 0); return None; }
                    Err((c, _)) => { eprintln!("llm: gemini stream {} -> HTTP {}", model, c); continue }
                }
            }
        }
        None
    }

    /// Streamed completion: `on_delta` gets each piece as it arrives (false = client gone, stop).
    /// Falls back to the blocking ladder (one delta) when no streaming provider answers before its first token.
    pub fn complete_stream(&self, prompt: &str, images: &[String], quality: &str, on_delta: &mut dyn FnMut(&str) -> bool) -> (String, String) {
        if images.is_empty() {
            if let Some(key) = self.key("GROQ_API_KEY") {
                if !benched("groq") {
                    match openai_stream(GROQ_URL, key, GROQ_MODEL, prompt, &[("User-Agent", "Mozilla/5.0")], &[("reasoning_effort", "low".into())], &[], FAST_TIMEOUT, on_delta) {
                        Ok(t) => return (t, "groq:gpt-oss-120b".into()),
                        Err((c, _)) => bench_for("groq", c),
                    }
                }
            }
        }
        if let Some(g) = self.gemini_stream(prompt, images, &self.ladder(!images.is_empty(), quality), on_delta) { return g; }
        if let Some(key) = self.key("OMNIROUTE_API_KEY") {
            if !benched("omniroute") {
                let combo = if images.is_empty() { "freellm-text" } else { "freellm-vision" };
                match openai_stream(&omni_url(), key, combo, prompt, &[], &[], images, OMNI_TIMEOUT, on_delta) {
                    Ok(t) => return (t, format!("omniroute:{}", combo)),
                    Err((c, _)) => { eprintln!("llm: omniroute stream -> {}", c); bench_for("omniroute", c) }
                }
            }
        }
        let (t, src) = self.complete(prompt, images, quality);
        if !t.trim().is_empty() { on_delta(&t); }
        (t, src)
    }

    /// (text, source); never fails -- worst case ("", "unavailable").
    /// Text: fastest first (Groq, Gemini flash-lite ladder, OmniRoute, then the slow tail). Vision: Gemini, OmniRoute, LLM7, NIM.
    pub fn complete(&self, prompt: &str, images: &[String], quality: &str) -> (String, String) {
        if images.is_empty() {
            if let Some(g) = self.groq(prompt) { return g; }
        }
        if let Some(g) = self.gemini(prompt, images, &self.ladder(!images.is_empty(), quality)) { return g; }
        if let Some(g) = self.omniroute(prompt, images) { return g; }
        if !images.is_empty() {
            if let Some(g) = self.llm7(prompt, images) { return g; }
            if let Some(g) = self.nim(prompt, images) { return g; }
            return (String::new(), "unavailable".into());
        }
        if let Some(g) = self.llm7(prompt, &[]) { return g; }
        if let Some(g) = self.nim(prompt, &[]) { return g; }
        if let Some(g) = self.openrouter(prompt) { return g; }
        if let Some(g) = self.ollama(prompt) { return g; }
        (String::new(), "unavailable".into())
    }
}

/// An abstraction so tests can stub the LLM.
pub trait Llm { fn complete(&self, prompt: &str, images: &[String], quality: &str) -> (String, String); }
impl Llm for FreeLLM { fn complete(&self, p: &str, i: &[String], q: &str) -> (String, String) { FreeLLM::complete(self, p, i, q) } }


use std::sync::{Arc, Mutex};
static OVERRIDE: Mutex<Option<Arc<dyn Llm + Send + Sync>>> = Mutex::new(None);
pub fn set_override(l: Option<Arc<dyn Llm + Send + Sync>>) { *OVERRIDE.lock().unwrap_or_else(|e| e.into_inner()) = l; }
/// FreeLLM().complete(...) unless a test stub is installed
pub fn complete(prompt: &str, images: &[String], quality: &str) -> (String, String) {
    let o = OVERRIDE.lock().unwrap_or_else(|e| e.into_inner()).clone();
    match o { Some(l) => l.complete(prompt, images, quality), None => FreeLLM::new().complete(prompt, images, quality) }
}

/// Streaming twin of `complete`; with a test stub installed it emits the stub's answer as a single delta.
pub fn complete_stream(prompt: &str, images: &[String], quality: &str, on_delta: &mut dyn FnMut(&str) -> bool) -> (String, String) {
    let o = OVERRIDE.lock().unwrap_or_else(|e| e.into_inner()).clone();
    match o {
        Some(l) => { let r = l.complete(prompt, images, quality); if !r.0.is_empty() { on_delta(&r.0); } r }
        None => FreeLLM::new().complete_stream(prompt, images, quality, on_delta),
    }
}
