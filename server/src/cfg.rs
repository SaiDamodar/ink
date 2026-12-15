//! Paths and constants. Everything that touches disk is overridable by env so tests never go near live data.
use std::path::PathBuf;
use std::sync::OnceLock;

pub struct Cfg {
    pub root: PathBuf,
    pub port: u16,
    pub here: PathBuf,
    pub beat: PathBuf,
    pub commands: PathBuf,
    pub presence: PathBuf,
    pub diag: PathBuf,
    pub devices_live: PathBuf,
    pub latex_cache: PathBuf,
    pub uploads: PathBuf,
    pub devices: PathBuf,
    pub inbox: PathBuf,
    pub recall_root: PathBuf,
    pub apk: PathBuf,
    pub cat: PathBuf,
    pub fg: PathBuf,
    pub home: PathBuf,
    pub ink_cli: PathBuf,
    pub doubt: PathBuf,
}

pub const PAGE_W: f64 = 1000.0;
pub const PAGE_H: f64 = 1414.0;
pub const RENDER_SCALE: f64 = 1.6;
pub const RENDER_BUDGET: f64 = 60e6;
pub const IDLE_BEFORE_OCR: f64 = 20.0;
pub const OCR_TRIES: i64 = 5;
pub const OCR_RETRY: f64 = 120.0;
pub const FONT_PATH: &str = "/usr/share/fonts/TTF/DejaVuSans.ttf";

pub fn envp_pub(k: &str, d: PathBuf) -> PathBuf { envp(k, d) }

fn envp(k: &str, d: PathBuf) -> PathBuf {
    match std::env::var(k) {
        Ok(v) if !v.is_empty() => PathBuf::from(v),
        _ => d,
    }
}

pub fn cfg() -> &'static Cfg {
    static C: OnceLock<Cfg> = OnceLock::new();
    C.get_or_init(|| {
        let home = PathBuf::from(std::env::var("HOME").unwrap_or_else(|_| "/root".into()));
        let cache = envp("INK_CACHE", home.join(".cache/ink"));
        let config = envp("INK_CONFIG", home.join(".config/ink"));
        let port = std::env::var("INK_PORT").ok().and_then(|v| v.parse().ok()).unwrap_or(7790);
        Cfg {
            root: envp("INK_ROOT", home.join("ink-notes/notes")),
            port,
            here: envp("INK_STATIC", std::env::current_dir().unwrap_or_default().join("web")),
            beat: cache.join("remote_beat"),
            commands: cache.join("commands.json"),
            presence: cache.join("presence.json"),
            diag: cache.join("diag.jsonl"),
            devices_live: cache.join("devices_live.json"),
            latex_cache: cache.join("latex"),
            uploads: cache.join("uploads"),
            devices: config.join("devices.json"),
            inbox: envp("INK_INBOX", home.join("ink-notes/inbox")),
            recall_root: envp("INK_RECALL_ROOT", cache.join("recall")),
            apk: envp("INK_APK", std::env::current_dir().unwrap_or_default().join("android/app/build/outputs/apk/release/app-release.apk")),
            cat: envp("INK_CAT", home.join("ink-notes/study")),
            fg: envp("INK_FG", config.join("focusguard")),
            ink_cli: envp("INK_CLI", home.join(".local/bin/ink")),
            doubt: envp("INK_DOUBT", home.join(".local/bin/doubt")),
            home,
        }
    })
}
