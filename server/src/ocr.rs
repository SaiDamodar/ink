//! Transcription (OCR) pipeline, AI tabs, magic/chat/quiz/autoname, error log, audio STT.
use crate::cfg::*;
use crate::llm;
use crate::pyjson::*;
use crate::render::*;
use crate::search::*;
use crate::store::*;
use crate::util::*;
use serde_json::{Map, Value};
use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard, OnceLock};

pub const PROMPT: &str = "This is a page of handwritten notes. Transcribe it faithfully as Markdown. Keep the writer's line breaks and lists. Write math in LaTeX ($...$). Describe diagrams in one italic line, e.g. *[diagram: Venn of A, B with overlap 12]*. Mark illegible words [?]. Output only the transcription.";

pub fn lang_hint(lang: Option<&str>) -> &'static str {
    match lang.unwrap_or("").to_lowercase().as_str() {
        "en" => "The writing is English. ",
        "hi" => "The writing is Hindi in Devanagari script. ",
        "mr" => "The writing is Marathi in Devanagari script. ",
        "hinglish" => "The writing mixes Hindi and English, often Hindi words in Latin script (Hinglish, e.g. song lyrics). Keep each word in the script it was written in. ",
        _ => "",
    }
}

fn arr<'a>(v: &'a Value, k: &str) -> &'a [Value] { v.get(k).and_then(|x| x.as_array()).map(|a| a.as_slice()).unwrap_or(&[]) }

pub fn untaped(doc: &Value) -> Value {
    let tapes: Vec<(f64, f64, f64, f64)> = arr(doc, "elements").iter().filter(|e| e.get("type").and_then(|t| t.as_str()) == Some("tape"))
        .map(|e| { let (x, y) = (fnum(e.get("x"), 0.0), fnum(e.get("y"), 0.0)); (x, y, x + fnum(e.get("w"), 0.0), y + fnum(e.get("h"), 0.0)) }).collect();
    let hidden = |st: &Value| {
        let pts = arr(st, "pts");
        let xs: Vec<f64> = pts.iter().map(|p| fnum(p.get(0), 0.0)).collect();
        let ys: Vec<f64> = pts.iter().map(|p| fnum(p.get(1), 0.0)).collect();
        let fmin = |v: &[f64]| v.iter().cloned().fold(f64::INFINITY, f64::min);
        let fmax = |v: &[f64]| v.iter().cloned().fold(f64::NEG_INFINITY, f64::max);
        let (cx, cy) = ((fmin(&xs) + fmax(&xs)) / 2.0, (fmin(&ys) + fmax(&ys)) / 2.0);
        tapes.iter().any(|(x0, y0, x1, y1)| *x0 <= cx && cx <= *x1 && *y0 <= cy && cy <= *y1)
    };
    let mut out = doc.as_object().cloned().unwrap_or_default();
    out.insert("strokes".into(), Value::Array(arr(doc, "strokes").iter().filter(|s| truthy_o(s.get("pts")) && !hidden(s)).cloned().collect()));
    out.insert("elements".into(), Value::Array(arr(doc, "elements").iter().filter(|e| e.get("type").and_then(|t| t.as_str()) != Some("tape")).cloned().collect()));
    Value::Object(out)
}

pub fn page_strokes(doc: &Value) -> BTreeMap<i64, Vec<Value>> {
    let mut out: BTreeMap<i64, Vec<Value>> = BTreeMap::new();
    for st in arr(doc, "strokes") {
        if let Some(p0) = arr(st, "pts").first() { out.entry((fnum(p0.get(1), 0.0) / PAGE_H).floor() as i64).or_default().push(st.clone()); }
    }
    out
}

pub fn typed_text(doc: &Value) -> String {
    let mut els: Vec<&Value> = arr(doc, "elements").iter().filter(|e| e.get("type").and_then(|t| t.as_str()) == Some("text") && e.get("text").and_then(|t| t.as_str()).map(|t| !t.trim().is_empty()).unwrap_or(false)).collect();
    els.sort_by(|a, b| (fnum(a.get("y"), 0.0), fnum(a.get("x"), 0.0)).partial_cmp(&(fnum(b.get("y"), 0.0), fnum(b.get("x"), 0.0))).unwrap_or(std::cmp::Ordering::Equal));
    els.iter().map(|e| e["text"].as_str().unwrap().trim().to_string()).collect::<Vec<_>>().join("\n")
}

fn dark_of(doc: &Value) -> bool { paper_style(doc.get("tpl").filter(|t| t.is_object()).unwrap_or(&Value::Null)).dark }

pub fn transcribe(js: &Path) -> R<()> {
    let doc = read_json(js)?;
    let png = with_suffix(js, ".png");
    render(&doc, &png)?;
    let md = with_suffix(js, ".md");
    let cache_f = with_suffix(js, ".ocrcache");
    let cache: Value = fs::read_to_string(&cache_f).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or(Value::Object(Map::new()));
    let (folder, note) = (folder_of(js), stem(js));
    let live = untaped(&doc);
    let by_page = page_strokes(&live);
    let (mut parts, mut sources, mut failed, mut new_cache) = (vec![], BTreeSet::new(), false, Map::new());
    let mut img: Option<image::GrayImage> = None;
    let mut ph = 0.0;
    if !by_page.is_empty() {
        let pm = render_pixmap(&live, None, None)?;
        let mut g = to_gray(&pm);
        drop(pm);
        if dark_of(&doc) { image::imageops::invert(&mut g); }
        let pages = as_i(doc.get("pages"), 1).max(1);
        ph = g.height() as f64 / pages as f64;
        img = Some(g);
    }
    for (pg, strokes) in &by_page {
        let key = md5_hex(&dumps_sorted(&Value::Array(strokes.clone())));
        let cached = cache.get(pg.to_string()).filter(|c| c.get("key").and_then(|k| k.as_str()) == Some(&key)).and_then(|c| c.get("text")).and_then(|t| t.as_str()).filter(|t| !t.is_empty()).map(String::from);
        let (text, source) = match cached {
            Some(t) => (t, "cache".to_string()),
            None => {
                let g = img.as_ref().unwrap();
                let y0 = ((*pg as f64 * ph) as i64).clamp(0, g.height() as i64 - 1) as u32;
                let y1 = ((((*pg + 1) as f64 * ph) as i64).clamp(y0 as i64 + 1, g.height() as i64)) as u32;
                let crop = image::imageops::crop_imm(g, 0, y0, g.width(), y1 - y0).to_image();
                let rgb = image::DynamicImage::ImageLuma8(crop).to_rgb8();
                let jpg = std::env::temp_dir().join(format!("ink-ocr-{}-{}.jpg", std::process::id(), pg));
                save_jpeg(&rgb, &jpg, 88)?;
                let r = llm::complete(&(lang_hint(doc.get("lang").and_then(|l| l.as_str())).to_string() + PROMPT), &[jpg.to_string_lossy().into_owned()], "bulk");
                let _ = fs::remove_file(&jpg);
                r
            }
        };
        if !text.trim().is_empty() {
            new_cache.insert(pg.to_string(), obj(vec![("key", key.clone().into()), ("text", text.clone().into())]));
            sources.insert(source);
            parts.push(format!("{}{}", if by_page.len() > 1 || *pg != 0 { format!("## Page {}\n\n", pg + 1) } else { String::new() }, text.trim()));
        } else { failed = true; }
    }
    if failed {
        let tries = { let mut f = failures(); let t = f.get(js).copied().unwrap_or(0) + 1; f.insert(js.to_path_buf(), t); t };
        if tries < OCR_TRIES { lock().entry(js.to_path_buf()).or_insert(now() + OCR_RETRY - IDLE_BEFORE_OCR); }
        parts.push(format!("*(transcription failed on some pages, attempt {}/{} — retrying)*", tries, OCR_TRIES));
    } else { failures().remove(js); }
    fs::write(&cache_f, dumps(&Value::Object(new_cache)))?;
    let typed = typed_text(&doc);
    if !typed.is_empty() { parts.insert(0, format!("## Typed\n\n{}", typed)); }
    let text = if parts.is_empty() { "*(empty page)*".to_string() } else { parts.join("\n\n") };
    let src = if sources.is_empty() { "none".to_string() } else { sources.into_iter().collect::<Vec<_>>().join(",") };
    fs::write(&md, format!("---\nsource: ink/{}/{}\nupdated: {}\nstrokes: {}\nocr: {}\n---\n\n# {}\n\n{}\n\n![[{}]]\n",
        folder, note, strftime("%Y-%m-%dT%H:%M:%S"), arr(&doc, "strokes").len(), src, note, text, fname(&png)))?;
    Ok(())
}

pub fn md5_hex(s: &str) -> String {
    use md5::{Digest, Md5};
    Md5::digest(s.as_bytes()).iter().map(|b| format!("{:02x}", b)).collect()
}

pub fn ocr_worker() {
    loop {
        std::thread::sleep(std::time::Duration::from_secs(5));
        let t = now();
        let due: Vec<PathBuf> = {
            let mut g = lock();
            let due: Vec<PathBuf> = g.iter().filter(|(_, ts)| t - **ts >= IDLE_BEFORE_OCR).map(|(p, _)| p.clone()).collect();
            for p in &due { g.remove(p); }
            due
        };
        for p in due {
            if p.exists() {
                match std::panic::catch_unwind(|| transcribe(&p)) {
                    Ok(Err(e)) => eprintln!("transcribe {}: {}", p.display(), e),
                    Err(_) => eprintln!("transcribe {}: panic", p.display()),
                    _ => {}
                }
            }
        }
    }
}

// ---------------------------------------------------------------- AI tabs
pub const AI_TEMPLATES: [(&str, &str, &[&str]); 21] = [
    ("Look", "Stuck on a question? Reads the page you last wrote on, finds where the working broke, and opens a worked answer with a diagram.", &["Where it broke", "Your rule"]),
    ("Summary", "Bring the note together into a short, clear overview: the central idea, the most important details and the practical takeaway.", &["Key Points", "Important Details", "Takeaway"]),
    ("Study Guide", "Reshape what was learned into a guide for revisiting the most important material. Group related concepts, examples and key relationships so studying feels less like rereading everything.", &["Core Ideas", "Relationships", "Examples", "Review"]),
    ("Key Terms", "Collect important terms, acronyms, formulas and frameworks. Each entry explains the meaning in context, making unfamiliar language easier to revisit.", &["Terms", "Definitions", "Acronyms", "Formulas"]),
    ("Lecture Notes", "Turn the lecture material into an easy-to-follow outline. Review topics, explanations, examples and important points in the order they were taught.", &["Topics", "Explanations", "Examples", "Emphasis"]),
    ("Open Questions", "Bring together open questions, missing details and choices that still need to be made, turning every unknown into a problem to follow up.", &["Unknowns", "Decisions", "Follow-ups"]),
    ("Action Items", "Collect the concrete next steps, with owners, dates and dependencies when they are known. Separate suggestions from agreed work.", &["Task", "Owner", "Deadline", "Dependency"]),
    ("Decision Log", "Keep a clear record of decisions, the reasons behind them, and anything still unresolved.", &["Decision", "Rationale", "Alternatives", "Follow-up"]),
    ("Timeline", "Put important moments, dates, decisions and upcoming milestones into a simple timeline; keep uncertain timing visible.", &["Events", "Milestones", "Dates", "Uncertainty"]),
    ("Idea Memo", "Shape fragments and early thinking into a memo to build on; keep the reasoning, possibilities and uncertainty visible.", &["Main Idea", "Reasoning", "Possibilities", "Next Steps"]),
    ("Document Brief", "A clear brief: purpose, key points, supporting details and anything still unclear or limited.", &["Purpose", "Key Claims", "Evidence", "Limitations"]),
    ("Pros & Cons", "Lay out the supported upsides, downsides and tradeoffs of a choice without inventing a recommendation.", &["Pros", "Cons", "Tradeoffs", "Unknowns"]),
    ("SWOT Analysis", "Look at the situation from four angles: what is going well, what needs attention, where opportunities lie and what could get in the way.", &["Strengths", "Weaknesses", "Opportunities", "Threats"]),
    ("Source Comparison", "Compare the sources side by side: where they agree, where they differ, where they conflict and what they do not cover.", &["Agreements", "Differences", "Conflicts", "Gaps"]),
    ("Canvas Breakdown", "Make sense of sketches, diagrams, labels and annotations in one place, separating handwritten notes from the material underneath.", &["Main Ideas", "Visual Structure", "Annotations", "Background"]),
    ("Meeting Minutes", "Clear meeting notes: main topics, discussion, decisions, action items and unresolved questions.", &["Topics", "Discussion", "Decisions", "Actions"]),
    ("Interview Notes", "A clear record of an interview: main questions, responses, details and follow-ups, without making up speaker roles or quotes.", &["Questions", "Responses", "Evidence", "Follow-ups"]),
    ("User Interview", "Organise user conversations around behaviour, needs, pain points, workarounds and feedback.", &["Behaviour", "Needs", "Pain Points", "Evidence"]),
    ("Sales Call", "A clear recap of the customer's situation, needs, concerns, commitments and next steps.", &["Needs", "Objections", "Commitments", "Next Steps"]),
    ("Customer Discovery", "Organise discovery conversations around problems, current approaches and what was learned; separate evidence from assumptions.", &["Problems", "Current Approach", "Evidence", "Hypotheses"]),
    ("BANT", "Sort the details into budget, authority, need and timing; show what is known and what is still missing.", &["Budget", "Authority", "Need", "Timeline"]),
];
pub fn template(name: &str) -> Option<(&'static str, &'static [&'static str])> { AI_TEMPLATES.iter().find(|t| t.0 == name).map(|t| (t.1, t.2)) }

fn jobs() -> MutexGuard<'static, Vec<(String, String)>> {
    static J: OnceLock<Mutex<Vec<(String, String)>>> = OnceLock::new();
    J.get_or_init(|| Mutex::new(vec![])).lock().unwrap_or_else(|e| e.into_inner())
}
pub fn ai_job_set(key: &str, v: &str) {
    let mut j = jobs();
    match j.iter_mut().find(|x| x.0 == key) { Some(x) => x.1 = v.into(), None => j.push((key.into(), v.into())) }
}
pub fn ai_job_pop(key: &str) { jobs().retain(|x| x.0 != key); }

pub fn slug(name: &str) -> String {
    let s = regex::Regex::new(r"[^a-z0-9]+").unwrap().replace_all(&name.to_lowercase(), "-").trim_matches('-').to_string();
    if s.is_empty() { "tab".into() } else { s }
}

pub fn note_text(js: &Path) -> R<String> {
    let md = with_suffix(js, ".md");
    if !md.exists() || mtime(&md)? < mtime(js)? { transcribe(js)?; }
    let mut text = if md.exists() { body_after_fm(&read_text_ignore(&md)?).to_string() } else { String::new() };
    text = regex::Regex::new(r"!\[\[[^\]]*\]\]").unwrap().replace_all(&text, "").trim().to_string();
    let pdf = with_suffix(js, ".pdf");
    if pdf.exists() {
        if let Some(r) = run_cmd(std::process::Command::new("pdftotext").args(["-layout"]).arg(&pdf).arg("-"), None, 60.0) {
            let o = r.out();
            if !o.trim().is_empty() { text.push_str("\n\n## Underlying PDF text\n"); text.extend(o.chars().take(20000)); }
        }
    }
    Ok(text)
}

const LOOK_STUCK: &str = "He pressed Look on this page of his handwritten note. Find the question he was working on last (lowest on the page, or the one whose working stops or goes wrong). Read his working line by line and name the exact line where it breaks. If the working is right so far, say so and give only the next step.";

/// Render a doubt site (index.html + local assets) to a multi-page A4 PDF with headless Chromium.
/// Forces the site's dark scheme (the tablet shows it dark), paints the page background into the margins,
/// no browser header/footer. Writes a temporary print.html into the site dir and removes it again.
pub fn site_to_pdf(site: &Path, pdf: &Path) -> R<()> {
    let idx = site.join("index.html");
    let mut html = read_text(&idx)?;
    let bg = regex::Regex::new(r"prefers-color-scheme:\s*dark\)\s*\{\s*body\s*\{\s*background:\s*(#[0-9a-fA-F]{3,8})").ok()
        .and_then(|re| re.captures(&html).map(|c| c[1].to_string()));
    let dark = bg.is_some();
    if dark {
        html = regex::Regex::new(r"@media\s*\(\s*prefers-color-scheme:\s*dark\s*\)").unwrap().replace_all(&html, "@media all").to_string();
    }
    let page_bg = bg.unwrap_or_else(|| "#ffffff".into());
    let css = format!("<style>@page{{size:210mm 297mm;margin:14mm 13mm;background:{bg}}}html{{background:{bg};-webkit-print-color-adjust:exact;print-color-adjust:exact}}body{{max-width:none!important;margin:0!important;padding:0!important;font-size:16px!important;line-height:1.65}}h2{{break-after:avoid}}svg,p,table,pre{{break-inside:avoid}}</style>", bg = page_bg);
    html = match html.rfind("</style>") { Some(i) => format!("{}{}{}", &html[..i + 8], css, &html[i + 8..]), None => format!("{}{}", html, css) };
    let pr = site.join("print.html");
    fs::write(&pr, html)?;
    let prof = tmpdir("ink-chrome-");
    let r = run_cmd(std::process::Command::new("chromium").args(["--headless=new", "--no-sandbox", "--disable-gpu", "--no-pdf-header-footer", "--virtual-time-budget=5000"])
        .arg(format!("--user-data-dir={}", prof.display())).arg(format!("--print-to-pdf={}", pdf.display())).arg(format!("file://{}", pr.display())), None, 90.0);
    let _ = fs::remove_file(&pr);
    let _ = fs::remove_dir_all(&prof);
    match r { Some(o) if o.code == 0 => Ok(()), _ => Err(Err::X("chromium pdf render failed".into())) }
}

fn look(js: &Path) -> R<String> {
    let doc = read_json(js)?;
    let by_page = page_strokes(&untaped(&doc));
    if by_page.is_empty() { return verr("nothing written on this note yet"); }
    let pg = *by_page.iter().max_by(|a, b| {
        let m = |v: &Vec<Value>| v.iter().map(|s| fnum(s.get("ts"), 0.0)).fold(0.0, f64::max);
        m(a.1).partial_cmp(&m(b.1)).unwrap_or(std::cmp::Ordering::Equal)
    }).unwrap().0;
    let jpg = tmpfile(".jpg");
    let site = tmpdir("ink-look-");
    let res = (|| -> R<String> {
        let pm = render_pixmap(&doc, None, None)?;
        // python renders to a temp .png: no pdf / assets beside it
        let mut im = to_rgb(&pm);
        drop(pm);
        let pages = as_i(doc.get("pages"), 1).max(1);
        let ph = im.height() as f64 / pages as f64;
        let y0 = ((pg as f64 * ph) as i64).clamp(0, im.height() as i64 - 1) as u32;
        let y1 = ((((pg + 1) as f64 * ph) as i64).clamp(y0 as i64 + 1, im.height() as i64)) as u32;
        let iw = im.width();
        let mut crop = image::imageops::crop(&mut im, 0, y0, iw, y1 - y0).to_image();
        if dark_of(&doc) { image::imageops::invert(&mut crop); }
        save_jpeg(&crop, &jpg, 88)?;
        let c = cfg();
        let r = run_cmd(std::process::Command::new(&c.doubt).arg(LOOK_STUCK).arg("--image").arg(&jpg).arg("--vision-fallback").arg("--site").arg(&site), None, 400.0).ok_or_else(|| Err::X("doubt not found".into()))?;
        if r.code != 0 {
            let t = if r.err().is_empty() { r.out() } else { r.err() };
            return verr(t.trim().lines().last().unwrap_or("").chars().take(200).collect::<String>());
        }
        let name = format!("Look {} {}", stem(js).chars().take(40).collect::<String>(), strftime("%d %b %H%M"));
        run_cmd(std::process::Command::new(&c.ink_cli).args(["mkdir", "Doubts"]), None, 30.0);
        // Normal PDF note (opens in the main editor, same toolbar as every note); the site stays attached as site.zip.
        // If the PDF render fails, fall back to the old web-page note so the answer is never lost.
        let pdf = tmpfile(".pdf");
        let as_pdf = site_to_pdf(&site, &pdf).is_ok() && fs::metadata(&pdf).map(|m| m.len() > 1000).unwrap_or(false);
        let w = if as_pdf {
            run_cmd(std::process::Command::new(&c.ink_cli).arg("import").arg(&pdf).arg("Doubts").args(["--name", &name]).arg("--attach").arg(&site), None, 120.0)
        } else {
            run_cmd(std::process::Command::new(&c.ink_cli).arg("web").arg(&site).args(["Doubts", "--name", &name]), None, 60.0)
        };
        let _ = fs::remove_file(&pdf);
        if w.map(|w| w.code != 0).unwrap_or(true) { return Err(Err::X("ink import failed".into())); }
        run_cmd(std::process::Command::new(&c.ink_cli).args(["open", &format!("Doubts/{}", name)]), None, 30.0);
        let o = r.out();
        let lines: Vec<&str> = o.trim().lines().collect();
        Ok(format!("## Where it broke\n{}\n\n## Full answer\nOpened on the tablet: **Doubts / {}** (diagram and working).\n\n_{}_", lines.first().unwrap_or(&""), name, lines.last().unwrap_or(&"")))
    })();
    let _ = fs::remove_file(&jpg);
    let _ = fs::remove_dir_all(&site);
    res
}

pub fn generate_tab(js: &Path, name: &str, custom: Option<&str>) {
    let key = format!("{}/{}/{}", folder_of(js), stem(js), name);
    let r = (|| -> R<()> {
        if name == "Look" {
            let d = with_suffix(js, ".ai");
            fs::create_dir_all(&d)?;
            let body = look(js)?;
            fs::write(d.join("look.md"), format!("---\ntab: Look\ngenerated: {}\nmodel: doubt\n---\n\n{}\n", strftime("%Y-%m-%dT%H:%M:%S"), body))?;
            ai_job_pop(&key);
            return Ok(());
        }
        let (desc, sections) = match template(name) { Some((d, s)) => (d.to_string(), s.to_vec()), None => (custom.unwrap_or("").to_string(), vec![]) };
        let body = note_text(js)?;
        if body.trim().is_empty() { return verr("nothing written on this note yet"); }
        let heads = if sections.is_empty() { "(choose sensible ## headings)".to_string() } else { sections.iter().map(|s| format!("## {}", s)).collect::<Vec<_>>().join("\n") };
        let prompt = format!("You are writing the '{}' tab for a student's handwritten note titled '{}'.\nPurpose: {}\n\nUse exactly these Markdown sections, in order:\n{}\n\nRules: ground every line in the note — never invent facts, names or numbers; if a section has nothing, write '_Nothing in this note._'. Be concise: bullets over paragraphs. Keep maths in LaTeX ($...$). No preamble, no closing remarks.\n\nNOTE:\n{}",
            name, stem(js), desc, heads, body.chars().take(30000).collect::<String>());
        let (text, source) = llm::complete(&prompt, &[], "best");
        if text.trim().is_empty() { return verr("AI unavailable right now — try again"); }
        let d = with_suffix(js, ".ai");
        fs::create_dir_all(&d)?;
        fs::write(d.join(format!("{}.md", slug(name))), format!("---\ntab: {}\ngenerated: {}\nmodel: {}\n---\n\n{}\n", name, strftime("%Y-%m-%dT%H:%M:%S"), source, text.trim()))?;
        ai_job_pop(&key);
        Ok(())
    })();
    if let Err(e) = r { ai_job_set(&key, &format!("error: {}", e)); }
}

pub fn list_tabs(js: &Path) -> Vec<Value> {
    let folder = folder_of(js);
    let note = stem(js);
    let mut out: Vec<Value> = vec![];
    let d = with_suffix(js, ".ai");
    let mut files = glob_children(&d, ".md");
    files.sort_by(|a, b| mtime(a).unwrap_or(0.0).partial_cmp(&mtime(b).unwrap_or(0.0)).unwrap_or(std::cmp::Ordering::Equal));
    let j = jobs().clone();
    let mut names = vec![];
    for f in files {
        let raw = read_text_ignore(&f).unwrap_or_default();
        let name = regex::Regex::new(r"(?m)^tab: (.+)$").unwrap().captures(&raw).map(|c| c[1].trim().to_string()).unwrap_or_else(|| stem(&f));
        let status = j.iter().find(|x| x.0 == format!("{}/{}/{}", folder, note, name)).map(|x| x.1.clone()).unwrap_or_else(|| "ready".into());
        out.push(obj(vec![("name", name.clone().into()), ("status", status.into()), ("md", body_after_fm(&raw).trim().to_string().into()), ("updated", mtime(&f).unwrap_or(0.0).into())]));
        names.push(name);
    }
    for (key, st) in &j {
        let mut it = key.rsplitn(3, '/');
        let (name, n, f) = (it.next().unwrap_or(""), it.next().unwrap_or(""), it.next().unwrap_or(""));
        if f == folder && n == note && !names.iter().any(|x| x == name) {
            out.push(obj(vec![("name", name.into()), ("status", st.clone().into()), ("md", "".into()), ("updated", 0.into())]));
        }
    }
    out
}

// ---------------------------------------------------------------- magic select, chat, quiz
pub fn render_crop(js: &Path, rect: &[f64]) -> R<PathBuf> {
    let doc = read_json(js)?;
    let tmp = tmpfile(".png");
    let _ = fs::remove_file(&tmp);
    let pm = render_pixmap(&doc, None, None)?;
    let mut im = to_rgb(&pm);
    drop(pm);
    let s = RENDER_SCALE;
    let v: Vec<f64> = (0..4).map(|i| rect.get(i).copied().unwrap_or(0.0).max(0.0) * s).collect();
    let pad = 20.0 * s;
    let (w, h) = (im.width() as i64, im.height() as i64);
    let x0 = ((v[0] - pad).max(0.0) as i64).min(w - 1);
    let y0 = ((v[1] - pad).max(0.0) as i64).min(h - 1);
    let x1 = (((v[2] + pad).min(w as f64)) as i64).max(x0 + 1).min(w);
    let y1 = (((v[3] + pad).min(h as f64)) as i64).max(y0 + 1).min(h);
    let mut crop = image::imageops::crop(&mut im, x0 as u32, y0 as u32, (x1 - x0) as u32, (y1 - y0) as u32).to_image();
    if dark_of(&doc) { image::imageops::invert(&mut crop); }
    let out = tmpfile(".jpg");
    save_jpeg(&crop, &out, 90)?;
    Ok(out)
}

fn magic_prompt(ask: &str, lang: &str) -> String {
    format!("{}This is a region the student circled on their handwritten CAT (Indian MBA entrance) prep page. {}First line: what you see in the circled region, in one sentence. Use Markdown; maths in LaTeX ($...$). Be concise.",
        lang_hint(Some(lang)),
        if !ask.is_empty() { format!("Their question: {}\n", ask) } else { "If it is a problem, solve it step by step and state the final answer clearly; if it is a concept or a passage, explain it simply with one example. ".to_string() })
}

pub fn magic_result(text: &str, source: &str) -> Value {
    let md = if text.trim().is_empty() { "Couldn't read that region — try circling it a bit larger.".to_string() } else { text.trim().to_string() };
    obj(vec![("md", md.into()), ("model", source.into())])
}

/// Streaming magic: `emit` per delta; returns the final {md, model}.
pub fn magic_stream(js: &Path, rect: &[f64], ask: &str, lang: &str, emit: &mut dyn FnMut(&str) -> bool) -> R<Value> {
    let img = render_crop(js, rect)?;
    let (text, source) = llm::complete_stream(&magic_prompt(ask, lang), &[img.to_string_lossy().into_owned()], "best", emit);
    let _ = fs::remove_file(&img);
    Ok(magic_result(&text, &source))
}

pub fn magic(js: &Path, rect: &[f64], ask: &str, lang: &str) -> R<Value> {
    let img = render_crop(js, rect)?;
    let prompt = magic_prompt(ask, lang);
    let (text, source) = llm::complete(&prompt, &[img.to_string_lossy().into_owned()], "best");
    let _ = fs::remove_file(&img);
    let md = if text.trim().is_empty() { "Couldn't read that region — try circling it a bit larger.".to_string() } else { text.trim().to_string() };
    Ok(obj(vec![("md", md.into()), ("model", source.into())]))
}

/// Cheap fingerprint of a file list (path + mtime): library context is rebuilt only when a note changed, was added or removed.
fn sig_of(files: &[PathBuf]) -> u64 {
    use std::hash::{Hash, Hasher};
    let mut h = std::collections::hash_map::DefaultHasher::new();
    for f in files {
        f.hash(&mut h);
        ((mtime(f).unwrap_or(0.0) * 1000.0) as i64).hash(&mut h);
        if fname(f).ends_with(".json") { ((mtime(&with_suffix(f, ".md")).unwrap_or(0.0) * 1000.0) as i64).hash(&mut h); }
    }
    h.finish()
}
static LIB_CACHE: Mutex<Option<(u64, usize, String)>> = Mutex::new(None);
static CITE_CACHE: Mutex<Option<(u64, usize, String, Vec<Value>)>> = Mutex::new(None);

pub fn library_text(limit: usize) -> String {
    let mut mds = rglob_ext(&cfg().root, ".md");
    sort_by_mtime_desc(&mut mds);
    let sig = sig_of(&mds);
    if let Some((s, l, t)) = LIB_CACHE.lock().unwrap_or_else(|e| e.into_inner()).as_ref() { if *s == sig && *l == limit { return t.clone(); } }
    let t = library_text_build(mds, limit);
    *LIB_CACHE.lock().unwrap_or_else(|e| e.into_inner()) = Some((sig, limit, t.clone()));
    t
}

fn library_text_build(mds: Vec<PathBuf>, limit: usize) -> String {
    let (mut parts, mut total) = (vec![], 0usize);
    for md in mds {
        let rel = rel_of(&md);
        let comps: Vec<String> = rel.components().map(|c| c.as_os_str().to_string_lossy().into_owned()).collect();
        if comps.first().map(|c| c.starts_with('.')).unwrap_or(false) || comps.iter().any(|x| x.ends_with(".ai")) { continue; }
        let body = strip_embeds(body_after_fm(&read_text_ignore(&md).unwrap_or_default()));
        if body.is_empty() || body.starts_with("*(empty") { continue; }
        let chunk = format!("### {}\n{}\n", with_suffix(&rel, "").to_string_lossy(), body);
        if total + chunk.chars().count() > limit { break; }
        total += chunk.chars().count();
        parts.push(chunk);
    }
    parts.join("\n")
}

/// Per-note chunk cache (library chat): a save re-parses only that note's json, not the whole library.
static CHUNK_CACHE: Mutex<Option<std::collections::HashMap<PathBuf, (i64, Vec<(i64, String)>)>>> = Mutex::new(None);

pub fn note_chunks(js: &Path, single: bool) -> R<Vec<(i64, String)>> {
    if single { return note_chunks_build(js, true); }
    let stamp = ((mtime(js).unwrap_or(0.0) * 1000.0) as i64) ^ (((mtime(&with_suffix(js, ".md")).unwrap_or(0.0) * 1000.0) as i64) << 1);
    if let Some((s, v)) = CHUNK_CACHE.lock().unwrap_or_else(|e| e.into_inner()).as_ref().and_then(|m| m.get(js)) { if *s == stamp { return Ok(v.clone()); } }
    let v = note_chunks_build(js, false)?;
    CHUNK_CACHE.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_with(Default::default).insert(js.to_path_buf(), (stamp, v.clone()));
    Ok(v)
}

fn note_chunks_build(js: &Path, single: bool) -> R<Vec<(i64, String)>> {
    let doc = read_json(js).unwrap_or(Value::Object(Map::new()));
    let mut pages: BTreeMap<i64, Vec<String>> = BTreeMap::new();
    for e in arr(&doc, "ocr") { pages.entry(as_i(e.get("page"), 0)).or_default().push(sget(e, "text")); }
    for (pg, t) in element_strings(&doc) { pages.entry(pg).or_default().push(t); }
    let mut out: Vec<(i64, String)> = pages.into_iter().map(|(pg, ts)| (pg + 1, ts.into_iter().filter(|t| !t.is_empty()).collect::<Vec<_>>().join("\n").trim().to_string())).filter(|c| !c.1.is_empty()).collect();
    if single {
        let t = note_text(js)?;
        if !t.trim().is_empty() { out.push((1, t)); }
    } else if out.is_empty() {
        let md = with_suffix(js, ".md");
        let t = if md.exists() { strip_embeds(body_after_fm(&read_text_ignore(&md)?)) } else { String::new() };
        if !t.is_empty() && !t.starts_with("*(empty") { out.push((1, t)); }
    }
    Ok(out)
}

pub fn cite_context(js: Option<&Path>, limit: usize) -> R<(String, Vec<Value>)> {
    let notes: Vec<PathBuf> = match js {
        Some(j) => vec![j.to_path_buf()],
        None => {
            let mut v = rglob_ext(&cfg().root, ".json");
            sort_by_mtime_desc(&mut v);
            v.into_iter().filter(|j| {
                let comps: Vec<String> = rel_of(j).components().map(|c| c.as_os_str().to_string_lossy().into_owned()).collect();
                !comps.first().map(|c| c.starts_with('.')).unwrap_or(false) && !comps.iter().any(|x| [".versions", ".bases", ".assets", ".ai"].iter().any(|e| x.ends_with(e)))
            }).collect()
        }
    };
    let sig = if js.is_none() { Some(sig_of(&notes)) } else { None };
    if let Some(sg) = sig {
        if let Some((s, l, t, c)) = CITE_CACHE.lock().unwrap_or_else(|e| e.into_inner()).as_ref() { if *s == sg && *l == limit { return Ok((t.clone(), c.clone())); } }
    }
    let r = cite_build(notes, js.is_some(), limit)?;
    if let Some(sg) = sig { *CITE_CACHE.lock().unwrap_or_else(|e| e.into_inner()) = Some((sg, limit, r.0.clone(), r.1.clone())); }
    Ok(r)
}

fn cite_build(notes: Vec<PathBuf>, single: bool, limit: usize) -> R<(String, Vec<Value>)> {
    let (mut parts, mut cites, mut total) = (vec![], vec![], 0usize);
    for j in notes {
        for (page, text) in note_chunks(&j, single)? {
            let f = folder_of(&j);
            let chunk = format!("[{}] {}{} p{}\n{}\n", cites.len() + 1, if f.is_empty() { String::new() } else { format!("{}/", f) }, stem(&j), page, text);
            if total + chunk.chars().count() > limit { return Ok((parts.join("\n"), cites)); }
            cites.push(obj(vec![("f", f.into()), ("note", stem(&j).into()), ("page", page.into())]));
            total += chunk.chars().count();
            parts.push(chunk);
        }
    }
    Ok((parts.join("\n"), cites))
}

fn chat_style(s: &str) -> &'static str {
    match s {
        "concise" => "Be concise: the answer first, minimal preamble.",
        "deep" => "Go deep: explain the underlying concept, why it works, edge cases, and a related example.",
        "tutor" => "Explain like a patient tutor: start from what the student likely knows, use an analogy, then check understanding with a short question. If they attached their own working, point out the first line where it went wrong.",
        _ => "Work step by step, numbering the steps; for maths show each line of working and check the result.",
    }
}
fn chat_length(s: &str) -> &'static str {
    match s { "short" => "Keep it under about 120 words.", "long" => "Be thorough; length is fine.", _ => "Aim for about 250 words." }
}

fn b64_head(s: &str) -> Option<Vec<u8>> {
    let head: String = s.chars().take(16).collect();
    let clean: Vec<u8> = head.bytes().filter(|b| b.is_ascii_alphanumeric() || *b == b'+' || *b == b'/').collect();
    if !head.is_ascii() || clean.len() % 4 == 1 { return None; }
    let val = |c: u8| -> u32 { match c { b'A'..=b'Z' => (c - b'A') as u32, b'a'..=b'z' => (c - b'a') as u32 + 26, b'0'..=b'9' => (c - b'0') as u32 + 52, b'+' => 62, _ => 63 } };
    let mut out = vec![];
    for ch in clean.chunks(4) {
        let mut n = 0u32;
        for (i, c) in ch.iter().enumerate() { n |= val(*c) << (18 - 6 * i as u32); }
        let k = match ch.len() { 4 => 3, 3 => 2, 2 => 1, _ => 0 };
        for i in 0..k { out.push((n >> (16 - 8 * i as u32)) as u8); }
    }
    Some(out)
}
pub fn chat_images(raw: Option<&Value>) -> Vec<(String, String)> {
    let mut out = vec![];
    for s in raw.and_then(|r| r.as_array()).map(|a| a.iter().take(3).collect::<Vec<_>>()).unwrap_or_default() {
        let Some(s) = s.as_str() else { continue };
        let s = if s.starts_with("data:") { s.split_once(',').map(|x| x.1).unwrap_or("") } else { s };
        let Some(head) = b64_head(s) else { continue };
        if s.len() < 8_000_000 && head.starts_with(&[0xff, 0xd8, 0xff]) { out.push(("image/jpeg".to_string(), s.to_string())); }
        else if s.len() < 8_000_000 && head.starts_with(b"\x89PNG") { out.push(("image/png".to_string(), s.to_string())); }
    }
    out
}

pub fn vision(prompt: &str, images: &[(String, String)]) -> R<String> {
    let fl = llm::FreeLLM::new();
    let mut content = vec![obj(vec![("type", "text".into()), ("text", prompt.into())])];
    for (m, d) in images { content.push(obj(vec![("type", "image_url".into()), ("image_url", obj(vec![("url", format!("data:{};base64,{}", m, d).into())]))])); }
    let body = obj(vec![("model", "freellm-vision".into()), ("stream", false.into()), ("max_tokens", 2048.into()),
        ("messages", Value::Array(vec![obj(vec![("role", "user".into()), ("content", Value::Array(content))])]))]);
    let r = llm::agent().post(&llm::omni_url()).timeout(std::time::Duration::from_secs(120)).set("Content-Type", "application/json")
        .set("Authorization", &format!("Bearer {}", fl.env.get("OMNIROUTE_API_KEY").cloned().unwrap_or_default())).send_string(&dumps(&body)).map_err(|e| Err::X(e.to_string()))?;
    let d: Value = serde_json::from_str(&r.into_string().map_err(|e| Err::X(e.to_string()))?)?;
    let t = d.pointer("/choices/0/message/content").and_then(|c| c.as_str()).unwrap_or("").trim().to_string();
    if t.is_empty() { return verr("empty vision answer"); }
    Ok(t)
}

pub type VisionFn<'a> = &'a dyn Fn(&str, &[(String, String)]) -> R<String>;

pub struct ChatPrep { pub prompt: String, pub images: Vec<(String, String)>, pub cites: Vec<Value>, pub web: bool, pub sources: Vec<Value> }

pub fn chat_prepare(js: Option<&Path>, messages: &[Value], web: bool, images: Option<&Value>, style: &str, length: &str) -> R<ChatPrep> {
    let images = chat_images(images);
    let (context, cites) = if web { (if let Some(j) = js { note_text(j)? } else { library_text(60000) }, vec![]) } else { cite_context(js, 60000)? };
    let scope = match js { Some(j) => format!("the note '{}'", stem(j)), None => "all of the student's notes (each starts with ### folder/name)".to_string() };
    let tail: Vec<&Value> = messages.iter().rev().take(12).collect::<Vec<_>>().into_iter().rev().collect();
    let convo = tail.iter().map(|m| format!("{}: {}", sget_or(m, "role", "user").to_uppercase(), sget_or(m, "text", ""))).collect::<Vec<_>>().join("\n");
    let mut prompt = format!("You are the study assistant inside the student's handwriting app. Answer from {} below; say plainly when the notes don't cover something, then answer from general knowledge marked as such. {}Markdown, maths in LaTeX. {} {} {}\n\nNOTES:\n{}\n\nCONVERSATION:\n{}\nASSISTANT:",
        scope,
        if web { "When you use a note from the library, name it. " } else { "The notes are split into numbered excerpts like [3] folder/note p2; after each claim taken from an excerpt cite it as [n] (only ids that exist). " },
        chat_style(style), chat_length(length),
        if !images.is_empty() { "The student attached image(s) (a question or their handwritten working) to the last message; read them carefully. " } else { "" },
        context.chars().take(60000).collect::<String>(), convo);
    let mut sources: Vec<Value> = vec![];
    if web && images.is_empty() {
        let q = messages.iter().rev().find(|m| m.get("role").and_then(|r| r.as_str()) == Some("user")).map(|m| sget(m, "text")).unwrap_or_default();
        sources = crate::web::ddg_search(&q).unwrap_or_default();
        if !sources.is_empty() {
            let hits = sources.iter().map(|r| format!("- {} ({}): {}", sget(r, "title"), sget(r, "url"), sget(r, "snippet"))).collect::<Vec<_>>().join("\n");
            prompt = prompt.replacen("\n\nCONVERSATION:", &format!("\n\nWEB RESULTS (cite by title):\n{}\n\nCONVERSATION:", hits), 1);
        }
    }
    Ok(ChatPrep { prompt, images, cites, web, sources })
}

/// Build the final JSON (md / model / citations | sources) from the model's text.
pub fn chat_finish(p: &ChatPrep, text: &str, source: &str) -> Value {
    // gpt-oss writes citations as 【3】; the app and the regex below speak [3]
    let md = if text.trim().is_empty() { "The AI is unavailable right now — try again in a minute.".to_string() } else { text.trim().replace('【', "[").replace('】', "]") };
    let mut out = Map::new();
    out.insert("md".into(), md.clone().into());
    out.insert("model".into(), source.into());
    if p.web { out.insert("sources".into(), Value::Array(p.sources.clone())); } else {
        let rx = regex::Regex::new(r"\[(\d+)\]").unwrap();
        let used: BTreeSet<usize> = rx.captures_iter(&md).filter_map(|c| c[1].parse::<usize>().ok()).filter(|n| *n >= 1 && *n <= p.cites.len()).collect();
        let list: Vec<Value> = used.into_iter().map(|n| { let mut m = Map::new(); m.insert("n".into(), n.into()); if let Some(o) = p.cites[n - 1].as_object() { for (k, v) in o { m.insert(k.clone(), v.clone()); } } Value::Object(m) }).collect();
        out.insert("citations".into(), Value::Array(list));
    }
    Value::Object(out)
}

pub fn chat(js: Option<&Path>, messages: &[Value], web: bool, images: Option<&Value>, style: &str, length: &str, vis: VisionFn) -> R<Value> {
    let p = chat_prepare(js, messages, web, images, style, length)?;
    let (mut text, mut source) = (String::new(), String::new());
    if !p.images.is_empty() {
        match vis(&p.prompt, &p.images) {
            Ok(t) => { text = t; source = "omniroute:freellm-vision".into(); }
            Err(_) => return Ok(obj(vec![("md", "I couldn't read the attached image(s) right now (vision model unavailable) — try again in a minute.".into()), ("model", "none".into())])),
        }
    }
    if text.is_empty() { let r = llm::complete(&p.prompt, &[], "best"); text = r.0; source = r.1; }
    Ok(chat_finish(&p, &text, &source))
}

fn json_obj_in(text: &str) -> Option<String> {
    let a = text.find('{')?;
    let b = text.rfind('}')?;
    if b < a { None } else { Some(text[a..=b].to_string()) }
}

/// Models put raw LaTeX backslashes (\( \, \{) in JSON strings; double every backslash that isn't a legal JSON escape.
pub fn fix_json_escapes_pub(s: &str) -> String { fix_json_escapes(s) }
fn fix_json_escapes(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 16);
    let mut it = s.chars().peekable();
    while let Some(c) = it.next() {
        if c != '\\' { out.push(c); continue; }
        match it.peek() {
            Some('"') | Some('\\') | Some('/') | Some('b') | Some('f') | Some('n') | Some('r') | Some('t') | Some('u') => { out.push('\\'); out.push(it.next().unwrap()); }
            _ => out.push_str("\\\\"),
        }
    }
    out
}

pub fn quiz(js: &Path, n: i64, difficulty: &str, types: &str) -> R<Value> {
    let body = note_text(js)?;
    if body.trim().is_empty() { return verr("nothing written on this note yet"); }
    let n = n.clamp(1, 30);
    let diff = if ["easy", "medium", "hard"].contains(&difficulty) { difficulty } else { "medium" };
    let kind = match types { "multiple" => "multiple-choice (2 or more correct options each)", "both" => "a mix of single-choice (one correct option) and multiple-choice (2 or more correct options)", _ => "single-choice (exactly one correct option)" };
    let prompt = format!("Write {} {}-difficulty {} questions that test understanding of this student's note (CAT prep). Return ONLY JSON: {{\"questions\":[{{\"q\":\"...\",\"options\":[\"A\",\"B\",\"C\",\"D\"],\"answers\":[0],\"hint\":\"a nudge without giving the answer away\",\"why\":\"one line\"}}]}}. answers = list of indexes of ALL correct options. Ground every question in the note; maths in LaTeX with every backslash doubled inside the JSON strings (\\\\frac, \\\\times).\n\nNOTE:\n{}",
        n, diff, kind, body.chars().take(30000).collect::<String>());
    let (text, source) = llm::complete(&prompt, &[], "best");
    let data: Value = match json_obj_in(&text) { Some(m) => serde_json::from_str(&m).or_else(|_| serde_json::from_str(&fix_json_escapes(&m)))?, None => Value::Object(Map::new()) };
    let mut qs = vec![];
    for q in arr(&data, "questions") {
        let Some(qo) = q.as_object() else { continue };
        let k = match qo.get("options") { Some(Value::Array(o)) if o.len() >= 2 => o.len() as i64, _ => continue };
        let ans_v = qo.get("answers").cloned().unwrap_or_else(|| Value::Array(vec![qo.get("answer").cloned().unwrap_or(Value::Null)]));
        let mut ans: Vec<i64> = match &ans_v { Value::Array(a) => a.iter().filter_map(|x| x.as_i64()).filter(|x| *x >= 0 && *x < k).collect(), _ => vec![] };
        ans.sort(); ans.dedup();
        if ans.is_empty() { continue; }
        let mut q2 = qo.clone();
        q2.insert("answers".into(), Value::Array(ans.iter().map(|x| (*x).into()).collect()));
        q2.insert("answer".into(), ans[0].into());
        q2.insert("multi".into(), (ans.len() > 1).into());
        qs.push(Value::Object(q2));
    }
    if qs.is_empty() { return verr("couldn't make a quiz from this note — try again"); }
    Ok(obj(vec![("questions", Value::Array(qs)), ("model", source.into())]))
}

pub fn autoname(js: &Path) -> R<Value> {
    let md = with_suffix(js, ".md");
    let body = if md.exists() { strip_embeds(body_after_fm(&read_text_ignore(&md)?)) } else { String::new() };
    if body.chars().count() < 80 { return Ok(obj(vec![("name", "".into())])); }
    let (text, _) = llm::complete(&format!("Give a short title (2-5 words, under 40 characters) for this student's handwritten note. Plain words only: no quotes, no punctuation at the end, no markdown. Output only the title.\n\nNOTE:\n{}", body.chars().take(6000).collect::<String>()), &[], "best");
    let line = text.trim().lines().next().unwrap_or("");
    let cleaned = regex::Regex::new(r"[^\w .,()&+-]+").unwrap().replace_all(line, " ").to_string();
    let cleaned = regex::Regex::new(r"\s+").unwrap().replace_all(&cleaned, " ").to_string();
    let name: String = cleaned.trim_matches(|c| " .,-".contains(c)).chars().take(40).collect::<String>().trim().to_string();
    Ok(obj(vec![("name", if name_ok(&name) { name } else { String::new() }.into())]))
}

fn errlog_lock() -> MutexGuard<'static, ()> {
    static L: OnceLock<Mutex<()>> = OnceLock::new();
    L.get_or_init(|| Mutex::new(())).lock().unwrap_or_else(|e| e.into_inner())
}

pub fn error_log(js: &Path, rect: &[f64], md: &str, ask: &str) -> R<Value> {
    let errlog = cfg().cat.join("error-log");
    fs::create_dir_all(&errlog)?;
    let eid = strftime("%Y-%m-%d-%H%M%S");
    let img = render_crop(js, rect)?;
    let dst = errlog.join(format!("{}.jpg", eid));
    if fs::rename(&img, &dst).is_err() { move_across(&img, &dst)?; }
    let folder = folder_of(js);
    let mut topic = folder.split('/').next().unwrap_or("").to_string();
    let mut gap: String = md.trim().lines().next().unwrap_or("(see page)").chars().take(120).collect();
    let (text, _) = llm::complete(&format!("A CAT aspirant logged this mistake. From the explanation below, return ONLY JSON {{\"topic\": \"section - topic, e.g. Quant - Mixtures\", \"gap\": \"the specific error or gap in <= 12 words\"}}.\n\nFolder: {}\nTheir question: {}\nExplanation:\n{}", folder, ask, md.chars().take(4000).collect::<String>()), &[], "bulk");
    if let Some(m) = json_obj_in(&text) {
        if let Ok(j) = serde_json::from_str::<Value>(&m) {
            if truthy_o(j.get("topic")) { topic = pystr(j.get("topic")).chars().take(60).collect(); }
            if truthy_o(j.get("gap")) { gap = pystr(j.get("gap")).chars().take(140).collect(); }
        }
    }
    let cell = |s: &str| s.replace('|', "/").replace('\n', " ").trim().to_string();
    fs::write(errlog.join(format!("{}.md", eid)), format!("---\ndate: {}\ntopic: {}\nsource: ink/{}/{}\nstatus: open\n---\n# {}\n\n**Gap:** {}\n\n![[{}.jpg]]\n\n{}{}\n",
        &eid[..10], topic, folder, stem(js), topic, gap, eid, if ask.is_empty() { String::new() } else { format!("**Asked:** {}\n\n", ask) }, md.trim()))?;
    let row = format!("| {} | {} | [{}](error-log/{}.md) | open |", &eid[..10], cell(&topic), cell(&gap), eid);
    let prog = cfg().cat.join("progress.md");
    let _g = errlog_lock();
    let text = fs::read_to_string(&prog).unwrap_or_default();
    let mut lines: Vec<String> = text.lines().map(String::from).collect();
    let h = lines.iter().position(|l| l.trim().to_lowercase() == "## error log");
    let sep = h.and_then(|h| (h..lines.len()).find(|i| lines[*i].starts_with("|--") || lines[*i].starts_with("|-")));
    match sep {
        Some(sep) => {
            if sep + 1 < lines.len() && lines[sep + 1].replace(' ', "") == "|—|—|—|—|" { lines[sep + 1] = row; } else { lines.insert(sep + 1, row); }
        }
        None => { lines.extend(["".into(), "## Error Log".into(), "".into(), "| Date | Topic | Error/Gap | Status |".into(), "|------|-------|-----------|--------|".into(), row]); }
    }
    let tmp = with_name(&prog, "progress.md.tmp");
    fs::write(&tmp, lines.join("\n") + "\n")?;
    fs::rename(&tmp, &prog)?;
    Ok(obj(vec![("ok", true.into()), ("id", eid.into()), ("topic", topic.into()), ("gap", gap.into())]))
}

// ---------------------------------------------------------------- audio transcription
pub fn stt_audio(audio: &Path) -> R<String> {
    let fl = llm::FreeLLM::new();
    let Some(key) = fl.key("GROQ_API_KEY").cloned() else { return verr("GROQ_API_KEY not configured") };
    let bnd = format!("inkbnd{}", crate::auth::rand_hex(8));
    let field = |n: &str, v: &str| format!("--{}\r\nContent-Disposition: form-data; name=\"{}\"\r\n\r\n{}\r\n", bnd, n, v).into_bytes();
    let mut body = field("model", "whisper-large-v3");
    body.extend(field("response_format", "verbose_json"));
    body.extend(format!("--{}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{}\"\r\nContent-Type: audio/mp4\r\n\r\n", bnd, fname(audio)).into_bytes());
    body.extend(fs::read(audio)?);
    body.extend(format!("\r\n--{}--\r\n", bnd).into_bytes());
    let r = llm::agent().post("https://api.groq.com/openai/v1/audio/transcriptions").timeout(std::time::Duration::from_secs(120))
        .set("Content-Type", &format!("multipart/form-data; boundary={}", bnd)).set("Authorization", &format!("Bearer {}", key)).set("User-Agent", "Mozilla/5.0")
        .send_bytes(&body).map_err(|e| Err::X(e.to_string()))?;
    let d: Value = serde_json::from_str(&r.into_string().map_err(|e| Err::X(e.to_string()))?)?;
    let segs: Vec<Value> = arr(&d, "segments").iter().filter(|x| x.get("text").and_then(|t| t.as_str()).map(|t| !t.trim().is_empty()).unwrap_or(false)).map(|x| {
        let r2 = |k: &str| (fnum(x.get(k), 0.0) * 100.0).round() / 100.0;
        obj(vec![("start_s", r2("start").into()), ("end_s", r2("end").into()), ("text", x["text"].as_str().unwrap().trim().into())])
    }).collect();
    Ok(dumps(&obj(vec![("segments", Value::Array(segs))])))
}

pub fn transcribe_audio(js: &Path, file: &str, stt: &dyn Fn(&Path) -> R<String>) -> R<Value> {
    let audio = with_suffix(js, ".assets").join(file);
    let cache = with_name(&audio, &format!("{}.transcript.json", fname(&audio)));
    if cache.exists() { return read_json(&cache); }
    let text = stt(&audio).map_err(|e| Err::V(format!("transcription failed: {}", e)))?;
    let data: Value = match json_obj_in(&text) { Some(m) => serde_json::from_str(&m).or_else(|_| serde_json::from_str(&fix_json_escapes(&m)))?, None => Value::Object(Map::new()) };
    let segs: Vec<Value> = arr(&data, "segments").iter().filter(|s| s.is_object() && s.get("text").is_some()).cloned().collect();
    let out = obj(vec![("segments", Value::Array(segs))]);
    fs::write(&cache, dumps(&out))?;
    Ok(out)
}

