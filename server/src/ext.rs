//! External-tool bridges: LaTeX (matplotlib via python3) and PDF outline (pypdf / mutool / qpdf).
use crate::cfg::cfg;
use crate::util::*;
use serde_json::Value;
use std::fs;
use std::path::Path;

const LATEX_PY: &str = r#"
import sys
try:
    import matplotlib
except ImportError:
    sys.exit(3)
try:
    matplotlib.use("Agg")
    from matplotlib.figure import Figure
    tex, dark, out = sys.argv[1], sys.argv[2] == "1", sys.argv[3]
    fig = Figure(dpi=300); fig.patch.set_alpha(0)
    fig.text(0, 0, tex if "$" in tex else f"${tex}$", fontsize=20, color="white" if dark else "black")
    fig.savefig(out, bbox_inches="tight", pad_inches=0.08, transparent=True)
except Exception as e:
    sys.stderr.write(str(e)); sys.exit(2)
"#;

pub enum LatexErr { Missing, Bad(String) }

pub fn latex_png(tex: &str, dark: bool) -> Result<Vec<u8>, LatexErr> {
    use sha1::{Digest, Sha1};
    let tex = tex.trim();
    if tex.is_empty() || tex.chars().count() > 2000 { return Err(LatexErr::Bad("tex must be 1-2000 chars".into())); }
    let h: String = Sha1::digest(format!("{}:{}", dark as i32, tex).as_bytes()).iter().map(|b| format!("{:02x}", b)).collect();
    let f = cfg().latex_cache.join(format!("{}.png", h));
    if !f.exists() {
        let _ = fs::create_dir_all(&cfg().latex_cache);
        let tmp = f.with_extension("tmp.png");
        let r = run_cmd(std::process::Command::new("python3").args(["-c", LATEX_PY, tex, if dark { "1" } else { "0" }]).arg(&tmp), None, 120.0);
        match r {
            Some(o) if o.code == 0 => { let _ = fs::rename(&tmp, &f); }
            Some(o) if o.code == 3 => return Err(LatexErr::Missing),
            Some(o) => return Err(LatexErr::Bad(format!("can't typeset that: {}", o.err().chars().take(160).collect::<String>()))),
            None => return Err(LatexErr::Missing),
        }
    }
    fs::read(&f).map_err(|e| LatexErr::Bad(e.to_string()))
}

const OUTLINE_PY: &str = r#"
import sys, json
try:
    from pypdf import PdfReader
except ImportError:
    sys.exit(3)
try:
    reader = PdfReader(sys.argv[1])
    out = []
    def walk(items, level):
        for it in items or []:
            if isinstance(it, list):
                walk(it, level + 1); continue
            try:
                page = reader.get_destination_page_number(it)
            except Exception:
                continue
            out.append({"title": str(it.title), "page": page, "level": level})
    walk(reader.outline, 0)
    print(json.dumps(out))
except Exception:
    sys.exit(2)
"#;

fn which(bin: &str) -> bool {
    std::env::var("PATH").unwrap_or_default().split(':').any(|d| Path::new(d).join(bin).is_file())
}

pub fn pdf_outline(pdf: &Path) -> Value {
    if !pdf.exists() { return Value::Array(vec![]); }
    if let Some(o) = run_cmd(std::process::Command::new("python3").args(["-c", OUTLINE_PY]).arg(pdf), None, 60.0) {
        if o.code == 0 { return serde_json::from_slice(&o.stdout).unwrap_or(Value::Array(vec![])); }
        if o.code != 3 { return Value::Array(vec![]); }
    }
    if which("mutool") {
        if let Some(r) = run_cmd(std::process::Command::new("mutool").args(["show"]).arg(pdf).arg("outline"), None, 15.0) {
            let rx = regex::Regex::new(r#"^(\t*)"([^"]*)"\D*(\d+)?"#).unwrap();
            let mut out = vec![];
            for line in r.out().lines() {
                if let Some(m) = rx.captures(line) {
                    let page = m.get(3).map(|p| (p.as_str().parse::<i64>().unwrap_or(1) - 1).max(0)).unwrap_or(0);
                    out.push(crate::pyjson::obj(vec![("title", m[2].to_string().into()), ("page", page.into()), ("level", m[1].len().into())]));
                }
            }
            return Value::Array(out);
        }
    }
    if which("qpdf") {
        if let Some(r) = run_cmd(std::process::Command::new("qpdf").args(["--json-key=outlines", "--json"]).arg(pdf), None, 15.0) {
            if let Ok(data) = serde_json::from_slice::<Value>(&r.stdout) {
                let mut pages = std::collections::HashMap::new();
                for (i, p) in data.get("pages").and_then(|p| p.as_array()).cloned().unwrap_or_default().iter().enumerate() {
                    if let Some(o) = p.get("object").and_then(|o| o.as_str()) { pages.insert(o.to_string(), i); }
                }
                fn walk(items: Option<&Value>, level: usize, pages: &std::collections::HashMap<String, usize>, out: &mut Vec<Value>) {
                    for it in items.and_then(|i| i.as_array()).cloned().unwrap_or_default() {
                        let obj = it.get("dest").and_then(|d| d.get("page")).and_then(|p| p.get("object")).and_then(|o| o.as_str()).unwrap_or("");
                        out.push(crate::pyjson::obj(vec![("title", it.get("title").and_then(|t| t.as_str()).unwrap_or("").into()), ("page", pages.get(obj).copied().unwrap_or(0).into()), ("level", level.into())]));
                        walk(it.get("kids"), level + 1, pages, out);
                    }
                }
                let mut out = vec![];
                walk(data.get("outlines"), 0, &pages, &mut out);
                return Value::Array(out);
            }
        }
    }
    Value::Array(vec![])
}
