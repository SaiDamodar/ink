use crate::selftest as st;
#[test] fn names_and_safety() { st::setup(); st::names(); }
#[test] fn pen_widths() { st::setup(); st::widths(); }
#[test] fn rendering() { st::setup(); st::rendering(); }
#[test] fn timeline() { st::setup(); st::timeline(); }
#[test] fn outline() { st::setup(); st::outline(); }
#[test] fn transcription_helpers() { st::setup(); st::transcription_helpers(); }
#[test] fn audio_transcription() { st::setup(); st::audio(); }
#[test] fn device_activity() { st::setup(); st::device_activity(); }
#[test] fn web_clip_pure() { st::setup(); st::web_pure(); }
#[test] fn merge_and_put() { st::setup(); st::merge(); }
#[test] fn podcast() { st::setup(); st::podcast(); }
#[test] fn element_search() { st::setup(); st::elements(); }
#[test] fn resumable_transfers() { st::setup(); st::transfers(); }
#[test] fn chat_images_and_vision() { st::setup(); st::chat_images(); }
#[test] fn regex_matcher() { st::setup(); st::matcher(); }
#[test] fn json_dumps_matches_python() { st::setup(); st::json(); }
#[test] fn stream_framing() { st::setup(); st::stream_framing(); }
#[test] fn json_escape_fix() { st::setup(); st::json_escape_fix(); }
#[test] fn look_site_to_pdf() {
    // Look answers are rendered to a multi-page dark A4 PDF; skipped where chromium is absent
    if std::process::Command::new("chromium").arg("--version").output().is_err() { return; }
    let d = std::env::temp_dir().join(format!("ink-site2pdf-{}", std::process::id()));
    std::fs::create_dir_all(&d).unwrap();
    let body: String = (0..120).map(|i| format!("<p>line {} of working text that wraps across the width of the page</p>", i)).collect();
    std::fs::write(d.join("index.html"), format!("<!doctype html><style>body{{background:#fff}}@media(prefers-color-scheme:dark){{body{{background:#26262a;color:#eee}}}}</style><h2>Hi</h2>{}", body)).unwrap();
    let pdf = d.join("o.pdf");
    crate::ocr::site_to_pdf(&d, &pdf).unwrap();
    let b = std::fs::read(&pdf).unwrap();
    assert!(b.starts_with(b"%PDF"));
    assert!(b.windows(6).filter(|w| w == b"/Page\n" || w == b"/Page ").count() >= 1);
    assert!(!d.join("print.html").exists());
    let _ = std::fs::remove_dir_all(&d);
}
