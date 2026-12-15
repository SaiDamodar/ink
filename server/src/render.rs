//! Page renderer: port of server.py render()/draw_element/shapes/tables/connectors onto tiny-skia.
use crate::cfg::*;
use crate::util::*;
use ab_glyph::{point, Font, FontVec, PxScale, ScaleFont};
use serde_json::Value;
use std::collections::HashMap;
use std::path::Path as FsPath;
use std::sync::OnceLock;
use tiny_skia::*;

pub type Rgb = [u8; 3];

pub fn rgb_of(v: Option<&Value>, default: Rgb) -> Rgb {
    let Some(Value::String(s)) = v else { return default };
    let h = s.trim_start_matches('#');
    let ch: Vec<char> = h.chars().collect();
    let mut out = [0u8; 3];
    for (n, i) in [0usize, 2, 4].iter().enumerate() {
        let part: String = ch.iter().skip(*i).take(2).collect();
        match u8::from_str_radix(part.trim(), 16) { Ok(x) if !part.trim().is_empty() => out[n] = x, _ => return default }
    }
    out
}

fn readable(rgb: Rgb, paper_dark: bool) -> bool {
    let lin = |v: u8| { let c = v as f64 / 255.0; if c <= 0.04045 { c / 12.92 } else { ((c + 0.055) / 1.055).powf(2.4) } };
    let y = 0.2126 * lin(rgb[0]) + 0.7152 * lin(rgb[1]) + 0.0722 * lin(rgb[2]);
    if paper_dark { y >= 0.1 } else { y <= 0.3 }
}
fn rgb_to_hls(r: f64, g: f64, b: f64) -> (f64, f64, f64) {
    let maxc = r.max(g).max(b);
    let minc = r.min(g).min(b);
    let sumc = maxc + minc;
    let rangec = maxc - minc;
    let l = sumc / 2.0;
    if minc == maxc { return (0.0, l, 0.0); }
    let s = if l <= 0.5 { rangec / sumc } else { rangec / (2.0 - maxc - minc) };
    let rc = (maxc - r) / rangec;
    let gc = (maxc - g) / rangec;
    let bc = (maxc - b) / rangec;
    let h = if r == maxc { bc - gc } else if g == maxc { 2.0 + rc - bc } else { 4.0 + gc - rc };
    ((h / 6.0).rem_euclid(1.0), l, s)
}
fn hls_v(m1: f64, m2: f64, hue: f64) -> f64 {
    let hue = hue.rem_euclid(1.0);
    if hue < 1.0 / 6.0 { return m1 + (m2 - m1) * hue * 6.0; }
    if hue < 0.5 { return m2; }
    if hue < 2.0 / 3.0 { return m1 + (m2 - m1) * (2.0 / 3.0 - hue) * 6.0; }
    m1
}
fn hls_to_rgb(h: f64, l: f64, s: f64) -> (f64, f64, f64) {
    if s == 0.0 { return (l, l, l); }
    let m2 = if l <= 0.5 { l * (1.0 + s) } else { l + s - (l * s) };
    let m1 = 2.0 * l - m2;
    (hls_v(m1, m2, h + 1.0 / 3.0), hls_v(m1, m2, h), hls_v(m1, m2, h - 1.0 / 3.0))
}
fn to_u8(f: f64) -> u8 { py_round(f * 255.0).clamp(0, 255) as u8 }
pub fn adapt_ink(rgb: Rgb, paper_dark: bool) -> Rgb {
    let (h, l, sat) = rgb_to_hls(rgb[0] as f64 / 255.0, rgb[1] as f64 / 255.0, rgb[2] as f64 / 255.0);
    let flip = if paper_dark { l < 0.5 } else { l > 0.5 };
    let mut l2 = if flip { 1.0 - l } else { l };
    if l2 == l && readable(rgb, paper_dark) { return rgb; }
    let conv = |l2: f64| { let (r, g, b) = hls_to_rgb(h, l2, sat); [to_u8(r), to_u8(g), to_u8(b)] };
    let mut out = conv(l2);
    for _ in 0..20 {
        if readable(out, paper_dark) { break; }
        l2 = (l2 + if paper_dark { 0.03 } else { -0.03 }).clamp(0.0, 1.0);
        out = conv(l2);
    }
    out
}
fn lum(rgb: Rgb) -> f64 { (0.299 * rgb[0] as f64 + 0.587 * rgb[1] as f64 + 0.114 * rgb[2] as f64) / 255.0 }
fn mix(a: Rgb, b: Rgb, f: f64) -> Rgb {
    let mut o = [0u8; 3];
    for i in 0..3 { o[i] = py_round(a[i] as f64 + (b[i] as f64 - a[i] as f64) * f).clamp(0, 255) as u8; }
    o
}

pub struct Ps { pub bg: Rgb, pub dark: bool, pub kind: String, pub gap: f64, pub lw: i64, pub rule: Rgb }
pub fn paper_style(tpl: &Value) -> Ps {
    let bg = rgb_of(tpl.get("bg"), [0, 0, 0]);
    let dark = lum(bg) < 0.5;
    let kind = tpl.get("kind").and_then(|v| v.as_str()).unwrap_or("rule").to_string();
    Ps {
        bg, dark, kind,
        gap: 7.27 * fnum(tpl.get("density"), 6.0),
        lw: py_round(fnum(tpl.get("lw"), 4.0) / 4.0).max(1),
        rule: mix(bg, if dark { [255, 255, 255] } else { [0, 0, 0] }, if dark { 0.25 } else { 0.2 }),
    }
}
pub fn hl_colour(c: Rgb, dark: bool) -> Rgb { if dark { mix([0, 0, 0], c, 0.42) } else { mix([255, 255, 255], c, 0.45) } }

pub fn pen_kind(st: &Value) -> String {
    match st.get("pk") {
        Some(v) if truthy(v) => pystr(Some(v)),
        _ => if truthy_o(st.get("pressured")) { "legacy".into() } else { "ball".into() },
    }
}
pub fn width_at(st: &Value, i: usize) -> f64 {
    let pts = st.get("pts").and_then(|p| p.as_array()).map(|a| a.as_slice()).unwrap_or(&[]);
    let w = fnum(st.get("w"), 3.0);
    if st.get("t").and_then(|v| v.as_str()) == Some("hl") { return w; }
    let kind = pen_kind(st);
    let pt = |k: usize, c: usize| fnum(pts.get(k).and_then(|p| p.get(c)), if c == 2 { 0.5 } else { 0.0 });
    let p = pt(i, 2);
    match kind.as_str() {
        "legacy" => w * (0.3 + p * 1.4),
        "natural" => { let pp = (p * (0.6 + fnum(st.get("sens"), 2.0) * 0.3)).min(1.0); w * (0.25 + 1.5 * pp) }
        "cal" => {
            let q = i.saturating_sub(1);
            let th = (pt(i, 1) - pt(q, 1)).atan2(pt(i, 0) - pt(q, 0));
            w * (0.3 + 1.4 * (th - std::f64::consts::FRAC_PI_4).sin().abs())
        }
        _ => w,
    }
}
pub fn render_scale(pages: i64) -> f64 { RENDER_SCALE.min((RENDER_BUDGET / (3.0 * PAGE_W * PAGE_H * pages.max(1) as f64)).sqrt()) }

// ---------------------------------------------------------------- font
pub struct Fnt { font: FontVec, pub size: i64, scale: PxScale }
static FONT_DATA: OnceLock<Option<Vec<u8>>> = OnceLock::new();
pub fn font(px: f64) -> Option<Fnt> {
    let data = FONT_DATA.get_or_init(|| std::fs::read(FONT_PATH).ok()).as_ref()?;
    let f = FontVec::try_from_vec(data.clone()).ok()?;
    let size = (px as i64).max(8);
    let upm = f.units_per_em().unwrap_or(2048.0);
    let scale = PxScale::from(size as f32 * f.height_unscaled() / upm);
    Some(Fnt { font: f, size, scale })
}
impl Fnt {
    fn adv(&self, a: char, b: Option<char>) -> f32 {
        let sf = self.font.as_scaled(self.scale);
        let ga = self.font.glyph_id(a);
        let mut w = sf.h_advance(ga).round();
        if let Some(b) = b { w += sf.kern(ga, self.font.glyph_id(b)).round(); }
        w
    }
    pub fn length(&self, s: &str) -> f64 {
        let cs: Vec<char> = s.chars().collect();
        let mut t = 0.0f32;
        for (i, c) in cs.iter().enumerate() { t += self.adv(*c, cs.get(i + 1).copied()); }
        t as f64
    }
    fn ascent(&self) -> f32 { self.font.as_scaled(self.scale).ascent().ceil() }
}
fn wrap(text: &str, f: &Fnt, width: f64) -> Vec<String> {
    let mut lines = vec![];
    for para in text.split('\n') {
        let mut line = String::new();
        for word in para.split(' ') {
            let cand = format!("{} {}", line, word).trim().to_string();
            if f.length(&cand) <= width || line.is_empty() { line = cand; } else { lines.push(std::mem::take(&mut line)); line = word.to_string(); }
        }
        lines.push(line);
    }
    lines
}

// ---------------------------------------------------------------- primitives
fn paint(c: Rgb) -> Paint<'static> {
    let mut p = Paint::default();
    p.set_color_rgba8(c[0], c[1], c[2], 255);
    p.anti_alias = true;
    p
}
fn fill_irect(pm: &mut Pixmap, x0: f64, y0: f64, x1: f64, y1: f64, c: Rgb) {
    let (w, h) = (pm.width() as i64, pm.height() as i64);
    let (x0, y0, x1, y1) = ((x0 as i64).max(0), (y0 as i64).max(0), (x1 as i64).min(w - 1), (y1 as i64).min(h - 1));
    if x1 < x0 || y1 < y0 { return; }
    let d = pm.data_mut();
    for y in y0..=y1 {
        let row = (y * w) as usize * 4;
        for x in x0..=x1 {
            let i = row + x as usize * 4;
            d[i] = c[0]; d[i + 1] = c[1]; d[i + 2] = c[2]; d[i + 3] = 255;
        }
    }
}
fn path_poly(pts: &[(f64, f64)], close: bool) -> Option<Path> {
    if pts.len() < 2 { return None; }
    let mut pb = PathBuilder::new();
    pb.move_to(pts[0].0 as f32, pts[0].1 as f32);
    for p in &pts[1..] { pb.line_to(p.0 as f32, p.1 as f32); }
    if close { pb.close(); }
    pb.finish()
}
fn stroke_poly(pm: &mut Pixmap, pts: &[(f64, f64)], c: Rgb, w: f64, round: bool) {
    let Some(path) = path_poly(pts, false) else { return };
    let mut s = Stroke::default();
    s.width = w as f32;
    s.line_cap = if round { LineCap::Round } else { LineCap::Butt };
    s.line_join = LineJoin::Round;
    pm.stroke_path(&path, &paint(c), &s, Transform::identity(), None);
}
fn fill_circle(pm: &mut Pixmap, cx: f64, cy: f64, r: f64, c: Rgb) {
    if let Some(p) = PathBuilder::from_circle(cx as f32, cy as f32, r.max(0.1) as f32) { pm.fill_path(&p, &paint(c), FillRule::Winding, Transform::identity(), None); }
}
fn fill_oval(pm: &mut Pixmap, x0: f64, y0: f64, x1: f64, y1: f64, c: Rgb) {
    if let Some(r) = Rect::from_ltrb(x0 as f32, y0 as f32, x1.max(x0 + 0.1) as f32, y1.max(y0 + 0.1) as f32) {
        if let Some(p) = PathBuilder::from_oval(r) { pm.fill_path(&p, &paint(c), FillRule::Winding, Transform::identity(), None); }
    }
}
fn fill_poly(pm: &mut Pixmap, pts: &[(f64, f64)], c: Rgb) {
    if let Some(p) = path_poly(pts, true) { pm.fill_path(&p, &paint(c), FillRule::Winding, Transform::identity(), None); }
}
fn rrect_path(x: f64, y: f64, x1: f64, y1: f64, r: f64) -> Option<Path> {
    let (w, h) = (x1 - x, y1 - y);
    let r = r.min(w / 2.0).min(h / 2.0).max(0.0);
    let k = r * 0.5522847498;
    let mut pb = PathBuilder::new();
    let f = |v: f64| v as f32;
    pb.move_to(f(x + r), f(y));
    pb.line_to(f(x1 - r), f(y));
    pb.cubic_to(f(x1 - r + k), f(y), f(x1), f(y + r - k), f(x1), f(y + r));
    pb.line_to(f(x1), f(y1 - r));
    pb.cubic_to(f(x1), f(y1 - r + k), f(x1 - r + k), f(y1), f(x1 - r), f(y1));
    pb.line_to(f(x + r), f(y1));
    pb.cubic_to(f(x + r - k), f(y1), f(x), f(y1 - r + k), f(x), f(y1 - r));
    pb.line_to(f(x), f(y + r));
    pb.cubic_to(f(x), f(y + r - k), f(x + r - k), f(y), f(x + r), f(y));
    pb.close();
    pb.finish()
}
fn fill_rrect(pm: &mut Pixmap, x: f64, y: f64, x1: f64, y1: f64, r: f64, c: Rgb) {
    if let Some(p) = rrect_path(x, y, x1, y1, r) { pm.fill_path(&p, &paint(c), FillRule::Winding, Transform::identity(), None); }
}
fn draw_text(pm: &mut Pixmap, x: f64, y: f64, text: &str, f: &Fnt, col: Rgb) {
    let sf = f.font.as_scaled(f.scale);
    let base = y as f32 + f.ascent();
    let mut pen = x as f32;
    let cs: Vec<char> = text.chars().collect();
    let (w, h) = (pm.width() as i32, pm.height() as i32);
    for (i, c) in cs.iter().enumerate() {
        let gid = f.font.glyph_id(*c);
        let g = gid.with_scale_and_position(f.scale, point(pen.round(), base.round()));
        if let Some(og) = f.font.outline_glyph(g) {
            let b = og.px_bounds();
            let d = pm.data_mut();
            og.draw(|gx, gy, cov| {
                let px = b.min.x as i32 + gx as i32;
                let py = b.min.y as i32 + gy as i32;
                if px < 0 || py < 0 || px >= w || py >= h || cov <= 0.0 { return; }
                let k = (py as usize * w as usize + px as usize) * 4;
                let a = cov.min(1.0);
                for ch in 0..3 { d[k + ch] = (col[ch] as f32 * a + d[k + ch] as f32 * (1.0 - a)).round() as u8; }
                d[k + 3] = (255.0 * a + d[k + 3] as f32 * (1.0 - a)).round() as u8;
            });
        }
        pen += f.adv(*c, cs.get(i + 1).copied());
        let _ = &sf;
    }
}

// ---------------------------------------------------------------- shapes
fn catmull(p: &[(f64, f64)], seg: usize) -> Vec<(f64, f64)> {
    if p.len() < 3 { return p.to_vec(); }
    let mut out = vec![];
    for i in 0..p.len() - 1 {
        let (p0, p1, p2, p3) = (p[i.saturating_sub(1)], p[i], p[i + 1], p[(p.len() - 1).min(i + 2)]);
        for k in 0..seg {
            let t = k as f64 / seg as f64;
            let (t2, t3) = (t * t, t * t * t);
            let f = |a: f64, b: f64, c: f64, d: f64| 0.5 * (2.0 * b + (-a + c) * t + (2.0 * a - 5.0 * b + 4.0 * c - d) * t2 + (-a + 3.0 * b - 3.0 * c + d) * t3);
            out.push((f(p0.0, p1.0, p2.0, p3.0), f(p0.1, p1.1, p2.1, p3.1)));
        }
    }
    out.push(*p.last().unwrap());
    out
}
type P2 = (f64, f64);
fn dash_walk(pts: &[P2], pattern: &[f64]) -> Vec<(P2, P2)> {
    let (mut idx, mut on, mut left) = (0usize, true, pattern[0]);
    let mut out = vec![];
    for w in pts.windows(2) {
        let ((x0, y0), (x1, y1)) = (w[0], w[1]);
        let seg = (x1 - x0).hypot(y1 - y0);
        if seg == 0.0 { continue; }
        let mut pos = 0.0;
        while pos < seg {
            let step = left.min(seg - pos);
            if on {
                let (t0, t1) = (pos / seg, (pos + step) / seg);
                out.push(((x0 + (x1 - x0) * t0, y0 + (y1 - y0) * t0), (x0 + (x1 - x0) * t1, y0 + (y1 - y0) * t1)));
            }
            pos += step;
            left -= step;
            if left <= 1e-6 { idx = (idx + 1) % pattern.len(); left = pattern[idx]; on = !on; }
        }
    }
    out
}
fn dashed_line(pm: &mut Pixmap, pts: &[P2], lt: Option<&str>, col: Rgb, lw: i64) {
    let lwf = lw as f64;
    let pattern: Vec<f64> = match lt {
        Some("dash") => vec![lwf * 3.0, lwf * 2.0],
        Some("dot") => vec![lwf * 0.6, lwf * 1.8],
        Some("dashdot") => vec![lwf * 3.0, lwf * 1.6, lwf * 0.6, lwf * 1.6],
        _ => { stroke_poly(pm, pts, col, lwf, false); return; }
    };
    for (p0, p1) in dash_walk(pts, &pattern) {
        if (p1.0 - p0.0).hypot(p1.1 - p0.1) < lwf {
            let (cx, cy) = ((p0.0 + p1.0) / 2.0, (p0.1 + p1.1) / 2.0);
            fill_oval(pm, cx - lwf / 2.0, cy - lwf / 2.0, cx + lwf / 2.0, cy + lwf / 2.0, col);
        } else { stroke_poly(pm, &[p0, p1], col, lwf, false); }
    }
}
fn ellipse_pts(x: f64, y: f64, w: f64, h: f64, steps: usize) -> Vec<P2> {
    let (cx, cy, rx, ry) = (x + w / 2.0, y + h / 2.0, w / 2.0, h / 2.0);
    (0..=steps).map(|i| { let a = 2.0 * std::f64::consts::PI * i as f64 / steps as f64; (cx + rx * a.cos(), cy + ry * a.sin()) }).collect()
}
fn head_wings(frm: P2, tip: P2, lw: i64, s: f64) -> [P2; 2] {
    let head = (18.0 * s).max(lw as f64 * 5.0).min((tip.0 - frm.0).hypot(tip.1 - frm.1) * 0.45);
    let ang = (frm.1 - tip.1).atan2(frm.0 - tip.0);
    let w = |dd: f64| (tip.0 + head * (ang + dd).cos(), tip.1 + head * (ang + dd).sin());
    [w(0.49), w(-0.49)]
}
fn pts_of(el: &Value) -> Vec<(f64, f64)> {
    el.get("pts").and_then(|v| v.as_array()).map(|a| a.iter().map(|p| (fnum(p.get(0), 0.0), fnum(p.get(1), 0.0))).collect()).unwrap_or_default()
}
fn base_col(el: &Value, ps: &Ps) -> Rgb {
    adapt_ink(rgb_of(el.get("c"), if ps.dark { [242, 242, 242] } else { [20, 20, 20] }), ps.dark)
}
fn draw_shape(pm: &mut Pixmap, el: &Value, x: f64, y: f64, w: f64, h: f64, s: f64, ps: &Ps) {
    let col = base_col(el, ps);
    let lw = py_round(fnum(el.get("size"), 3.0) * s).max(1);
    let fill = if truthy_o(el.get("bg")) { Some(rgb_of(el.get("bg"), [255, 255, 255])) } else { None };
    let pts: Vec<P2> = pts_of(el).into_iter().map(|(px, py)| (x + px * w, y + py * h)).collect();
    let lt = el.get("lt").and_then(|v| v.as_str());
    let k = el.get("kind").and_then(|v| v.as_str()).unwrap_or("");
    match k {
        "rect" => {
            if let Some(f) = fill { fill_irect(pm, x, y, x + w, y + h, f); }
            dashed_line(pm, &[(x, y), (x + w, y), (x + w, y + h), (x, y + h), (x, y)], lt, col, lw);
        }
        "ellipse" => {
            if let Some(f) = fill { fill_oval(pm, x, y, x + w, y + h, f); }
            dashed_line(pm, &ellipse_pts(x, y, w, h, 72), lt, col, lw);
        }
        "tri" | "poly" if pts.len() >= 3 => {
            if let Some(f) = fill { fill_poly(pm, &pts, f); }
            let mut c = pts.clone(); c.push(pts[0]);
            dashed_line(pm, &c, lt, col, lw);
        }
        "line" | "arrow" | "curve" if pts.len() >= 2 => {
            let line = if k == "curve" { catmull(&pts, 12) } else { pts.clone() };
            dashed_line(pm, &line, lt, col, lw);
            let heads = match el.get("heads") { Some(v) if truthy(v) => pystr(Some(v)), _ => if k == "arrow" { "end".into() } else { "none".into() } };
            let n = line.len();
            if heads == "end" || heads == "both" {
                let [w0, w1] = head_wings(line[n - 2], line[n - 1], lw, s);
                stroke_poly(pm, &[w0, line[n - 1], w1], col, lw as f64, false);
            }
            if heads == "both" {
                let [w0, w1] = head_wings(line[1], line[0], lw, s);
                stroke_poly(pm, &[w0, line[0], w1], col, lw as f64, false);
            }
        }
        "cylinder" => {
            let ry = 0.12;
            dashed_line(pm, &ellipse_pts(x, y, w, 2.0 * ry * h, 72), lt, col, lw);
            let bcy = y + h * (1.0 - ry);
            let steps2 = 36;
            let bottom: Vec<P2> = (0..=steps2).map(|i| { let a = std::f64::consts::PI + i as f64 * std::f64::consts::PI / steps2 as f64; (x + w * (0.5 + 0.5 * a.cos()), bcy + ry * h * a.sin()) }).collect();
            dashed_line(pm, &bottom, lt, col, lw);
            dashed_line(pm, &[(x, y + ry * h), (x, y + h * (1.0 - ry))], lt, col, lw);
            dashed_line(pm, &[(x + w, y + ry * h), (x + w, y + h * (1.0 - ry))], lt, col, lw);
        }
        "cone" => {
            let ry = 0.12;
            let apex = (x + w * 0.5, y);
            dashed_line(pm, &ellipse_pts(x, y + h * (1.0 - 2.0 * ry), w, 2.0 * ry * h, 72), lt, col, lw);
            dashed_line(pm, &[apex, (x, y + h * (1.0 - ry))], lt, col, lw);
            dashed_line(pm, &[apex, (x + w, y + h * (1.0 - ry))], lt, col, lw);
        }
        "cube" => {
            let (fbl, fbr, ftr, ftl) = ((x, y + h), (x + 0.65 * w, y + h), (x + 0.65 * w, y + 0.35 * h), (x, y + 0.35 * h));
            let (btl, btr, bbr) = ((x + 0.35 * w, y), (x + w, y), (x + w, y + 0.65 * h));
            dashed_line(pm, &[fbl, fbr, ftr, ftl, fbl], lt, col, lw);
            dashed_line(pm, &[ftl, ftr, btr, btl, ftl], lt, col, lw);
            dashed_line(pm, &[fbr, ftr, btr, bbr, fbr], lt, col, lw);
        }
        "axes" => {
            let (o, xe, ye) = ((x + 0.06 * w, y + 0.94 * h), (x + 0.97 * w, y + 0.94 * h), (x + 0.06 * w, y + 0.03 * h));
            for end in [xe, ye] {
                dashed_line(pm, &[o, end], lt, col, lw);
                let [w0, w1] = head_wings(o, end, lw, s);
                stroke_poly(pm, &[w0, end, w1], col, lw as f64, false);
            }
        }
        _ => {}
    }
}

// ---------------------------------------------------------------- tables
fn tbl_edges(fracs: &[f64], total: f64) -> Vec<f64> {
    let mut e = vec![0.0];
    let mut acc = 0.0;
    for f in fracs { acc += f * total; e.push(acc); }
    e
}
fn tbl_merges(tbl: &Value) -> Vec<[i64; 4]> {
    tbl.get("merge").and_then(|v| v.as_array()).map(|a| a.iter().filter_map(|m| { let m = m.as_array()?; if m.len() < 4 { return None; } Some([as_i(m.get(0), 0), as_i(m.get(1), 0), as_i(m.get(2), 1), as_i(m.get(3), 1)]) }).collect()).unwrap_or_default()
}
fn merge_at(ms: &[[i64; 4]], r: i64, c: i64) -> Option<[i64; 4]> {
    ms.iter().copied().find(|[sr, sc, rs, cs]| *sr <= r && r < sr + rs && *sc <= c && c < sc + cs)
}
fn draw_table(pm: &mut Pixmap, el: &Value, x: f64, y: f64, w: f64, h: f64, s: f64, ps: &Ps) {
    let tbl = el.get("tbl").cloned().unwrap_or(Value::Null);
    let farr = |k: &str| -> Vec<f64> {
        match tbl.get(k).and_then(|v| v.as_array()) { Some(a) if !a.is_empty() => a.iter().map(|v| fnum(Some(v), 0.0)).collect(), _ => vec![1.0] }
    };
    let (rows_f, cols_f) = (farr("rows"), farr("cols"));
    let (nr, nc) = (rows_f.len() as i64, cols_f.len() as i64);
    let (col_e, row_e) = (tbl_edges(&cols_f, w), tbl_edges(&rows_f, h));
    let col = base_col(el, ps);
    let lw = py_round(fnum(el.get("size"), 2.0) * s).max(1);
    let ms = tbl_merges(&tbl);
    let origin = |r: i64, c: i64| merge_at(&ms, r, c).map(|m| (m[0], m[1])).unwrap_or((r, c));
    for i in 0..=nr {
        for c in 0..nc {
            if 0 < i && i < nr && origin(i - 1, c) == origin(i, c) { continue; }
            stroke_poly(pm, &[(x + col_e[c as usize], y + row_e[i as usize]), (x + col_e[c as usize + 1], y + row_e[i as usize])], col, lw as f64, false);
        }
    }
    for j in 0..=nc {
        for r in 0..nr {
            if 0 < j && j < nc && origin(r, j - 1) == origin(r, j) { continue; }
            stroke_poly(pm, &[(x + col_e[j as usize], y + row_e[r as usize]), (x + col_e[j as usize], y + row_e[r as usize + 1])], col, lw as f64, false);
        }
    }
    let cells = tbl.get("cells").cloned().unwrap_or(Value::Null);
    let Some(f) = font(20.0 * s) else { return };
    // blocks
    let mut seen = vec![vec![false; nc as usize]; nr as usize];
    for r in 0..nr {
        for c in 0..nc {
            if seen[r as usize][c as usize] { continue; }
            let [sr, sc, rs, cs] = merge_at(&ms, r, c).unwrap_or([r, c, 1, 1]);
            for rr in sr..(sr + rs).min(nr) { for cc in sc..(sc + cs).min(nc) { if rr >= 0 && cc >= 0 { seen[rr as usize][cc as usize] = true; } } }
            let text = cells.get(format!("{},{}", sr, sc)).and_then(|c| c.get("t")).and_then(|t| t.as_str()).unwrap_or("");
            if text.is_empty() { continue; }
            let pad = 6.0 * s;
            let cell_w = col_e[(sc + cs).min(nc) as usize] - col_e[sc as usize];
            for (i, ln) in wrap(text, &f, cell_w - 2.0 * pad).iter().enumerate() {
                draw_text(pm, x + col_e[sc as usize] + pad, y + row_e[sr as usize] + pad + i as f64 * f.size as f64 * 1.3, ln, &f, col);
            }
        }
    }
}

// ---------------------------------------------------------------- connectors
fn anchor_point(e: &Value, fx: f64, fy: f64) -> P2 {
    let (x, y, w, h) = (fnum(e.get("x"), 0.0), fnum(e.get("y"), 0.0), fnum(e.get("w"), 0.0), fnum(e.get("h"), 0.0));
    let (cx, cy) = (x + w / 2.0, y + h / 2.0);
    let (lx, ly) = (x + fx * w - cx, y + fy * h - cy);
    let rot = fnum(e.get("rot"), 0.0).to_radians();
    let (c, sn) = (rot.cos(), rot.sin());
    (cx + lx * c - ly * sn, cy + lx * sn + ly * c)
}
fn id_key(v: Option<&Value>) -> Option<String> {
    match v { Some(Value::String(s)) => Some(s.clone()), Some(Value::Null) | None => None, Some(o) => Some(crate::pyjson::dumps(o)) }
}
type ById<'a> = HashMap<String, &'a Value>;
fn resolve_end(anchor: Option<&Value>, by_id: &ById) -> Option<P2> {
    let a = anchor.filter(|a| !a.is_null())?;
    if a.get("x").is_some() { return Some((fnum(a.get("x"), 0.0), fnum(a.get("y"), 0.0))); }
    let e = by_id.get(&id_key(a.get("id"))?)?;
    if truthy_o(a.get("center")) { return Some((fnum(e.get("x"), 0.0) + fnum(e.get("w"), 0.0) / 2.0, fnum(e.get("y"), 0.0) + fnum(e.get("h"), 0.0) / 2.0)); }
    Some(anchor_point(e, fnum(a.get("fx"), 0.5), fnum(a.get("fy"), 0.5)))
}
fn rotated_corners(e: &Value) -> Vec<P2> {
    let (x, y, w, h) = (fnum(e.get("x"), 0.0), fnum(e.get("y"), 0.0), fnum(e.get("w"), 0.0), fnum(e.get("h"), 0.0));
    let (cx, cy) = (x + w / 2.0, y + h / 2.0);
    let rot = fnum(e.get("rot"), 0.0).to_radians();
    let (c, sn) = (rot.cos(), rot.sin());
    [(-w / 2.0, -h / 2.0), (w / 2.0, -h / 2.0), (w / 2.0, h / 2.0), (-w / 2.0, h / 2.0)].iter().map(|(lx, ly)| (cx + lx * c - ly * sn, cy + lx * sn + ly * c)).collect()
}
fn seg_t(p1: P2, p2: P2, p3: P2, p4: P2) -> Option<f64> {
    let (d1x, d1y) = (p2.0 - p1.0, p2.1 - p1.1);
    let (d2x, d2y) = (p4.0 - p3.0, p4.1 - p3.1);
    let denom = d1x * d2y - d1y * d2x;
    if denom.abs() < 1e-6 { return None; }
    let t = ((p3.0 - p1.0) * d2y - (p3.1 - p1.1) * d2x) / denom;
    let u = ((p3.0 - p1.0) * d1y - (p3.1 - p1.1) * d1x) / denom;
    if (0.0..=1.0).contains(&t) && (0.0..=1.0).contains(&u) { Some(t) } else { None }
}
fn clip_to_box(near: P2, far: P2, e: &Value) -> P2 {
    let mut best: Option<(f64, P2)> = None;
    let poly = rotated_corners(e);
    for i in 0..4 {
        let (a, b) = (poly[i], poly[(i + 1) % 4]);
        if let Some(t) = seg_t(far, near, a, b) {
            if best.map(|x| t > x.0).unwrap_or(true) && t > -1.0 { best = Some((t, (far.0 + t * (near.0 - far.0), far.1 + t * (near.1 - far.1)))); }
        }
    }
    best.map(|x| x.1).unwrap_or(near)
}
fn conn_side(anchor: Option<&Value>, by_id: &ById) -> Option<P2> {
    let a = anchor.filter(|a| !a.is_null())?;
    if a.get("x").is_some() || truthy_o(a.get("center")) { return None; }
    let e = by_id.get(&id_key(a.get("id"))?)?;
    let (fx, fy) = (fnum(a.get("fx"), 0.5), fnum(a.get("fy"), 0.5));
    let d = [fx, 1.0 - fx, fy, 1.0 - fy];
    let mut mi = 0;
    for i in 1..4 { if d[i] < d[mi] { mi = i; } }
    let (lx, ly) = [(-1.0, 0.0), (1.0, 0.0), (0.0, -1.0), (0.0, 1.0)][mi];
    let r = fnum(e.get("rot"), 0.0).to_radians();
    Some((lx * r.cos() - ly * r.sin(), lx * r.sin() + ly * r.cos()))
}
fn conn_path(el: &Value, a: P2, b: P2, na: Option<P2>, nb: Option<P2>) -> Vec<P2> {
    let snap = |n: P2| -> (i32, i32) { if n.0.abs() >= n.1.abs() { (if n.0 >= 0.0 { 1 } else { -1 }, 0) } else { (0, if n.1 >= 0.0 { 1 } else { -1 }) } };
    let bends: Vec<P2> = pts_of(el);
    let kind = el.get("route").and_then(|v| v.as_str()).unwrap_or("");
    if !bends.is_empty() {
        let mut cp = vec![a];
        cp.extend(&bends);
        cp.push(b);
        if kind != "curved" { return cp; }
        let mut out = vec![];
        for i in 0..cp.len() - 1 {
            let (p0, p1, p2, p3) = (cp[i.saturating_sub(1)], cp[i], cp[i + 1], cp[(i + 2).min(cp.len() - 1)]);
            for k in 0..8 {
                let t = k as f64 / 8.0;
                let f = |a: f64, b: f64, c: f64, d: f64| 0.5 * (2.0 * b + (c - a) * t + (2.0 * a - 5.0 * b + 4.0 * c - d) * t * t + (-a + 3.0 * b - 3.0 * c + d) * t.powi(3));
                out.push((f(p0.0, p1.0, p2.0, p3.0), f(p0.1, p1.1, p2.1, p3.1)));
            }
        }
        out.push(b);
        return out;
    }
    if kind == "elbow" {
        let da = snap(na.unwrap_or((b.0 - a.0, b.1 - a.1)));
        let db = snap(nb.unwrap_or((a.0 - b.0, a.1 - b.1)));
        let (pa, pb) = ((a.0 + da.0 as f64 * 20.0, a.1 + da.1 as f64 * 20.0), (b.0 + db.0 as f64 * 20.0, b.1 + db.1 as f64 * 20.0));
        let (a_h, b_h) = (da.0 != 0, db.0 != 0);
        let mid: Vec<P2> = if a_h != b_h {
            vec![if a_h { (pb.0, pa.1) } else { (pa.0, pb.1) }]
        } else if a_h {
            let facing = da.0 == -db.0 && (pb.0 - pa.0) * da.0 as f64 >= 0.0;
            let mx = if facing { (pa.0 + pb.0) / 2.0 } else if da.0 > 0 { pa.0.max(pb.0) } else { pa.0.min(pb.0) };
            vec![(mx, pa.1), (mx, pb.1)]
        } else {
            let facing = da.1 == -db.1 && (pb.1 - pa.1) * da.1 as f64 >= 0.0;
            let my = if facing { (pa.1 + pb.1) / 2.0 } else if da.1 > 0 { pa.1.max(pb.1) } else { pa.1.min(pb.1) };
            vec![(pa.0, my), (pb.0, my)]
        };
        let mut o = vec![a, pa];
        o.extend(mid);
        o.push(pb);
        o.push(b);
        return o;
    }
    if kind == "curved" {
        let dist = (b.0 - a.0).hypot(b.1 - a.1);
        if dist > 1e-3 {
            let ua = na.unwrap_or(((b.0 - a.0) / dist, (b.1 - a.1) / dist));
            let ub = nb.unwrap_or(((a.0 - b.0) / dist, (a.1 - b.1) / dist));
            let c1 = (a.0 + ua.0 * dist * 0.4, a.1 + ua.1 * dist * 0.4);
            let c2 = (b.0 + ub.0 * dist * 0.4, b.1 + ub.1 * dist * 0.4);
            return (0..25).map(|i| {
                let t = i as f64 / 24.0;
                let f = |a: f64, c1: f64, c2: f64, b: f64| (1.0 - t).powi(3) * a + 3.0 * (1.0 - t).powi(2) * t * c1 + 3.0 * (1.0 - t) * t * t * c2 + t.powi(3) * b;
                (f(a.0, c1.0, c2.0, b.0), f(a.1, c1.1, c2.1, b.1))
            }).collect();
        }
    }
    vec![a, b]
}
fn conn_head(pm: &mut Pixmap, style: &str, frm: P2, tip: P2, lw: i64, s: f64, col: Rgb) {
    if style == "none" { return; }
    if style == "arrow" {
        let [w0, w1] = head_wings(frm, tip, lw, s);
        stroke_poly(pm, &[w0, tip, w1], col, lw as f64, false);
        return;
    }
    let ln = (14.0 * s).max(lw as f64 * 4.0).min((tip.0 - frm.0).hypot(tip.1 - frm.1) * 0.45);
    let ang = (frm.1 - tip.1).atan2(frm.0 - tip.0);
    let (ux, uy) = (ang.cos(), ang.sin());
    let at = |al: f64, sd: f64| (tip.0 + ux * al - uy * sd, tip.1 + uy * al + ux * sd);
    match style {
        "bar" => stroke_poly(pm, &[at(0.0, ln / 2.0), at(0.0, -ln / 2.0)], col, lw as f64, false),
        "circle" => { let c = at(ln / 2.0, 0.0); fill_oval(pm, c.0 - ln / 2.0, c.1 - ln / 2.0, c.0 + ln / 2.0, c.1 + ln / 2.0, col); }
        "tri" => fill_poly(pm, &[tip, at(ln * 1.3, ln * 0.6), at(ln * 1.3, -ln * 0.6)], col),
        "rect" => fill_poly(pm, &[at(0.0, ln / 2.0), at(ln, ln / 2.0), at(ln, -ln / 2.0), at(0.0, -ln / 2.0)], col),
        _ => fill_poly(pm, &[tip, at(ln / 2.0, ln / 2.0), at(ln, 0.0), at(ln / 2.0, -ln / 2.0)], col),
    }
}
fn draw_connector(pm: &mut Pixmap, el: &Value, elements: &[Value], s: f64, ps: &Ps) {
    let mut by_id: ById = HashMap::new();
    for e in elements { if let Some(k) = id_key(e.get("id")) { by_id.insert(k, e); } }
    let (Some(raw_a), Some(raw_b)) = (resolve_end(el.get("cfrom"), &by_id), resolve_end(el.get("cto"), &by_id)) else { return };
    let ref_e = |a: Option<&Value>| a.and_then(|a| id_key(a.get("id"))).and_then(|k| by_id.get(&k).copied());
    let (el_a, el_b) = (ref_e(el.get("cfrom")), ref_e(el.get("cto")));
    let bends = pts_of(el);
    let next_a = bends.first().copied().unwrap_or(raw_b);
    let next_b = bends.last().copied().unwrap_or(raw_a);
    let a = el_a.map(|e| clip_to_box(raw_a, next_a, e)).unwrap_or(raw_a);
    let b = el_b.map(|e| clip_to_box(raw_b, next_b, e)).unwrap_or(raw_b);
    let path: Vec<P2> = conn_path(el, a, b, conn_side(el.get("cfrom"), &by_id), conn_side(el.get("cto"), &by_id)).into_iter().map(|(x, y)| (x * s, y * s)).collect();
    if path.len() < 2 { return; }
    let col = base_col(el, ps);
    let lw = py_round(fnum(el.get("size"), 2.4) * s).max(1);
    dashed_line(pm, &path, el.get("lt").and_then(|v| v.as_str()), col, lw);
    let legacy = match el.get("heads") { Some(v) if truthy(v) => pystr(Some(v)), _ => "end".into() };
    let hs = match el.get("hs") { Some(v) if truthy(v) => pystr(Some(v)), _ => if legacy == "both" { "arrow".into() } else { "none".into() } };
    let he = match el.get("he") { Some(v) if truthy(v) => pystr(Some(v)), _ => if legacy == "end" || legacy == "both" { "arrow".into() } else { "none".into() } };
    let n = path.len();
    conn_head(pm, &he, path[n - 2], path[n - 1], lw, s, col);
    conn_head(pm, &hs, path[1], path[0], lw, s, col);
}

// ---------------------------------------------------------------- elements
fn paste_rgb(pm: &mut Pixmap, im: &image::RgbImage, x0: i64, y0: i64) {
    let (w, h) = (pm.width() as i64, pm.height() as i64);
    let d = pm.data_mut();
    for (yy, row) in im.rows().enumerate() {
        let y = y0 + yy as i64;
        if y < 0 || y >= h { continue; }
        for (xx, px) in row.enumerate() {
            let x = x0 + xx as i64;
            if x < 0 || x >= w { continue; }
            let i = (y * w + x) as usize * 4;
            d[i] = px[0]; d[i + 1] = px[1]; d[i + 2] = px[2]; d[i + 3] = 255;
        }
    }
}
fn draw_flat(pm: &mut Pixmap, el: &Value, s: f64, assets: Option<&FsPath>, ps: &Ps) {
    let (x, y, w, h) = (fnum(el.get("x"), 0.0) * s, fnum(el.get("y"), 0.0) * s, fnum(el.get("w"), 0.0) * s, fnum(el.get("h"), 0.0) * s);
    let kind = el.get("type").and_then(|v| v.as_str()).unwrap_or("");
    match kind {
        "image" => {
            let f = assets.map(|a| a.join(el.get("file").and_then(|v| v.as_str()).unwrap_or("")));
            if let Some(f) = f.filter(|f| f.is_file()) {
                if let Ok(im) = image::open(&f) {
                    let im = im.to_rgb8();
                    let im = image::imageops::resize(&im, (w as u32).max(1), (h as u32).max(1), image::imageops::FilterType::CatmullRom);
                    paste_rgb(pm, &im, x as i64, y as i64);
                }
            }
        }
        "text" | "sticky" => {
            let Some(f) = font(fnum(el.get("size"), 28.0) * s) else { return };
            let pad = if kind == "sticky" { 14.0 * s } else { 0.0 };
            let text = match el.get("text") { Some(Value::String(t)) => t.clone(), Some(Value::Null) | None => String::new(), o => pystr(o) };
            let lines = wrap(&text, &f, w - 2.0 * pad);
            let lh = f.size as f64 * 1.3;
            if kind == "sticky" {
                fill_rrect(pm, x, y, x + w, y + h.max(lines.len() as f64 * lh + 2.0 * pad), 10.0 * s, rgb_of(el.get("bg"), [255, 230, 150]));
            }
            let mut col = rgb_of(el.get("c"), if kind == "sticky" { [30, 30, 30] } else if ps.dark { [235, 235, 235] } else { [20, 20, 20] });
            if kind != "sticky" && !truthy_o(el.get("bg")) { col = adapt_ink(col, ps.dark); }
            for (i, ln) in lines.iter().enumerate() { draw_text(pm, x + pad, y + pad + i as f64 * lh, ln, &f, col); }
        }
        "tape" => fill_rrect(pm, x, y, x + w, y + h, 6.0 * s, rgb_of(el.get("c"), [110, 140, 200])),
        "shape" => draw_shape(pm, el, x, y, w, h, s, ps),
        "table" => draw_table(pm, el, x, y, w, h, s, ps),
        _ => {}
    }
}
fn draw_element(pm: &mut Pixmap, el: &Value, s: f64, assets: Option<&FsPath>, ps: &Ps) {
    let rot = fnum(el.get("rot"), 0.0).rem_euclid(360.0);
    if rot == 0.0 { return draw_flat(pm, el, s, assets, ps); }
    let (x, y, w, h) = (fnum(el.get("x"), 0.0) * s, fnum(el.get("y"), 0.0) * s, fnum(el.get("w"), 0.0) * s, fnum(el.get("h"), 0.0) * s);
    let (lw, lh) = (((w as i64) + 2).max(1) as u32, ((h as i64) + 2).max(1) as u32);
    let Some(mut layer) = Pixmap::new(lw, lh) else { return };
    let mut e2 = el.clone();
    if let Some(o) = e2.as_object_mut() { o.insert("x".into(), 0.into()); o.insert("y".into(), 0.into()); o.insert("rot".into(), 0.into()); }
    draw_flat(&mut layer, &e2, s, assets, ps);
    let (cx, cy) = (x + w / 2.0, y + h / 2.0);
    let tf = Transform::identity().pre_translate(cx as f32, cy as f32).pre_rotate(rot as f32).pre_translate(-(lw as f32) / 2.0, -(lh as f32) / 2.0);
    let pp = PixmapPaint { quality: FilterQuality::Bicubic, ..Default::default() };
    pm.draw_pixmap(0, 0, layer.as_ref(), &pp, tf, None);
}

// ---------------------------------------------------------------- main render
fn sarr<'a>(doc: &'a Value, k: &str) -> &'a [Value] { doc.get(k).and_then(|v| v.as_array()).map(|a| a.as_slice()).unwrap_or(&[]) }

pub fn render_pixmap(doc: &Value, pdf: Option<&FsPath>, assets: Option<&FsPath>) -> R<Pixmap> {
    let pages = as_i(doc.get("pages"), 1).max(1);
    let empty = Value::Null;
    let ps = paper_style(doc.get("tpl").filter(|t| t.is_object()).unwrap_or(&empty));
    let s = render_scale(pages);
    let (wi, hi) = ((PAGE_W * s) as u32, (PAGE_H * pages as f64 * s) as u32);
    let mut paper = Pixmap::new(wi, hi).ok_or_else(|| Err::X("image too large".into()))?;
    paper.fill(Color::from_rgba8(ps.bg[0], ps.bg[1], ps.bg[2], 255));
    let w = wi as f64;
    let (k, gap, lw) = (ps.kind.as_str(), ps.gap, ps.lw as f64);
    let rule = ps.rule;
    for pg in 0..pages {
        let (top, bot) = (PAGE_H * pg as f64, PAGE_H * (pg + 1) as f64);
        if ["rule", "grid", "cornell", "cornellB", "legal", "engineering"].contains(&k) && gap > 0.0 {
            let mut y = top + gap;
            while y < bot { fill_irect(&mut paper, 0.0, y * s, w, y * s + lw - 1.0, rule); y += gap; }
        }
        if (k == "grid" || k == "engineering") && gap > 0.0 {
            let mut x = gap;
            while x < PAGE_W { fill_irect(&mut paper, x * s, top * s, x * s + lw - 1.0, bot * s, rule); x += gap; }
        }
        if k == "dot" && gap > 0.0 {
            let mut y = top + gap;
            while y < bot {
                let mut x = gap;
                while x < PAGE_W { fill_oval(&mut paper, x * s - 1.5, y * s - 1.5, x * s + 1.5, y * s + 1.5, rule); x += gap; }
                y += gap;
            }
        }
        if k == "cornell" {
            fill_irect(&mut paper, PAGE_W * 0.28 * s, top * s, PAGE_W * 0.28 * s + 1.0, (top + PAGE_H * 0.8) * s, rule);
            fill_irect(&mut paper, 0.0, (top + PAGE_H * 0.8) * s, w, (top + PAGE_H * 0.8) * s + 1.0, rule);
        }
        if k == "legal" { fill_irect(&mut paper, PAGE_W * 0.12 * s, top * s, PAGE_W * 0.12 * s + 1.0, bot * s, [200, 60, 60]); }
        if k == "cornellB" {
            fill_irect(&mut paper, 0.0, (top + PAGE_H * 0.1) * s, w, (top + PAGE_H * 0.1) * s + 1.0, rule);
            fill_irect(&mut paper, PAGE_W * 0.28 * s, (top + PAGE_H * 0.1) * s, PAGE_W * 0.28 * s + 1.0, bot * s, rule);
        }
        if k == "engineering" && gap > 0.0 {
            let strong = mix(rule, if ps.dark { [255, 255, 255] } else { [0, 0, 0] }, 0.35);
            let g5 = gap * 5.0;
            let mut y = top + g5;
            while y < bot { fill_irect(&mut paper, 0.0, y * s, w, y * s + lw, strong); y += g5; }
            let mut x = g5;
            while x < PAGE_W { fill_irect(&mut paper, x * s, top * s, x * s + lw, bot * s, strong); x += g5; }
        }
        if k == "music" {
            let mut y = top + 90.0;
            while y + 4.0 * 14.0 < bot - 40.0 {
                for j in 0..5 { fill_irect(&mut paper, 60.0 * s, (y + j as f64 * 14.0) * s, (PAGE_W - 60.0) * s, (y + j as f64 * 14.0) * s + lw - 1.0, rule); }
                y += 120.0;
            }
        }
    }
    if let (true, Some(pdf)) = (truthy_o(doc.get("pdf")), pdf.filter(|p| p.exists())) {
        let td = tmpdir("ink-pdf-");
        let _ = std::process::Command::new("pdftoppm").args(["-r", "110", "-png"]).arg(pdf).arg(td.join("p")).stdout(std::process::Stdio::null()).stderr(std::process::Stdio::null()).status();
        let mut files: Vec<_> = std::fs::read_dir(&td).map(|r| r.flatten().map(|e| e.path()).filter(|p| { let n = fname(p); n.starts_with("p-") && n.ends_with(".png") }).collect()).unwrap_or_default();
        files.sort();
        let pm: Vec<i64> = match doc.get("pmap") { Some(Value::Array(a)) if !a.is_empty() => a.iter().map(|v| as_i(Some(v), -1)).collect(), _ => (0..pages).collect() };
        for i in 0..pages {
            let j = pm.get(i as usize).copied().unwrap_or(i);
            if j < 0 || j as usize >= files.len() { continue; }
            let Ok(im) = image::open(&files[j as usize]) else { continue };
            let im = im.to_rgb8();
            let hh = (wi as f64 * im.height() as f64 / im.width() as f64) as u32;
            let mut im = image::imageops::resize(&im, wi, hh.max(1), image::imageops::FilterType::CatmullRom);
            if ps.dark { image::imageops::invert(&mut im); }
            let top = (PAGE_H * i as f64 * s + (PAGE_H * s - hh as f64) / 2.0) as i64;
            paste_rgb(&mut paper, &im, 0, top.max((PAGE_H * i as f64 * s) as i64));
        }
        let _ = std::fs::remove_dir_all(&td);
    }
    let elements = sarr(doc, "elements");
    for el in elements {
        match el.get("type").and_then(|v| v.as_str()) {
            Some("image") | Some("text") | Some("sticky") | Some("shape") | Some("table") => draw_element(&mut paper, el, s, assets, &ps),
            Some("connector") => draw_connector(&mut paper, el, elements, s, &ps),
            _ => {}
        }
    }
    for pg in 1..pages { fill_irect(&mut paper, 0.0, (PAGE_H * pg as f64 - 8.0) * s, w, (PAGE_H * pg as f64 + 8.0) * s, [35, 35, 35]); }
    let ink0 = if ps.dark { [242, 242, 242] } else { [20, 20, 20] };
    let strokes = sarr(doc, "strokes");
    let is_hl = |st: &Value| st.get("t").and_then(|v| v.as_str()) == Some("hl");
    if strokes.iter().any(is_hl) {
        let neutral = if ps.dark { 0u8 } else { 255u8 };
        let mut hl = Pixmap::new(wi, hi).ok_or_else(|| Err::X("image too large".into()))?;
        hl.fill(Color::from_rgba8(neutral, neutral, neutral, 255));
        for st in strokes.iter().filter(|s| is_hl(s)) { draw_stroke(&mut hl, st, s, hl_colour(rgb_of(st.get("c"), ink0), ps.dark)); }
        let (pd, hd) = (paper.data_mut(), hl.data());
        if ps.dark { for (a, b) in pd.iter_mut().zip(hd) { if *b > *a { *a = *b; } } } else { for (a, b) in pd.iter_mut().zip(hd) { if *b < *a { *a = *b; } } }
        drop(hl);
    }
    for st in strokes.iter().filter(|s| !is_hl(s)) { draw_stroke(&mut paper, st, s, adapt_ink(rgb_of(st.get("c"), ink0), ps.dark)); }
    for el in elements { if el.get("type").and_then(|v| v.as_str()) == Some("tape") { draw_element(&mut paper, el, s, assets, &ps); } }
    Ok(paper)
}

/// PIL draws `width=round(w)` lines (a -1 px emulation of its slanted wide lines made real handwriting worse)
fn pil_w(w: f64) -> f64 { w.round().max(1.0) + 1.0 }

fn draw_stroke(pm: &mut Pixmap, st: &Value, s: f64, col: Rgb) {
    let pts: Vec<P2> = st.get("pts").and_then(|p| p.as_array()).map(|a| a.iter().map(|p| (fnum(p.get(0), 0.0) * s, fnum(p.get(1), 0.0) * s)).collect()).unwrap_or_default();
    if pts.is_empty() { return; }
    let is_hl = st.get("t").and_then(|v| v.as_str()) == Some("hl");
    let constant = is_hl || !matches!(pen_kind(st).as_str(), "natural" | "cal" | "legacy");
    if constant {
        let w = (width_at(st, 0) * s).max(1.0);
        if pts.len() > 1 { stroke_poly(pm, &pts, col, pil_w(w), true); }
        fill_circle(pm, pts[0].0, pts[0].1, w / 2.0 + 0.8, col);
        return;
    }
    for (i, p) in pts.iter().enumerate() {
        let w = (width_at(st, i) * s).max(1.0);
        if i > 0 { stroke_poly(pm, &[pts[i - 1], *p], col, pil_w(w), false); }
        fill_circle(pm, p.0, p.1, w / 2.0 + 0.8, col);
    }
}

pub fn save_png(pm: &Pixmap, out: &FsPath) -> R<()> {
    let tmp = with_name(out, &format!("{}.tmp", fname(out)));
    {
        let f = std::io::BufWriter::new(std::fs::File::create(&tmp)?);
        let mut enc = png::Encoder::new(f, pm.width(), pm.height());
        enc.set_color(png::ColorType::Rgb);
        enc.set_depth(png::BitDepth::Eight);
        enc.set_compression(png::Compression::Default);
        enc.set_filter(png::FilterType::Sub);
        let mut wr = enc.write_header().map_err(|e| Err::X(e.to_string()))?;
        let mut sw = wr.stream_writer().map_err(|e| Err::X(e.to_string()))?;
        let mut row = vec![0u8; pm.width() as usize * 3];
        for r in pm.data().chunks(pm.width() as usize * 4) {
            for (i, px) in r.chunks(4).enumerate() { row[i * 3] = px[0]; row[i * 3 + 1] = px[1]; row[i * 3 + 2] = px[2]; }
            std::io::Write::write_all(&mut sw, &row)?;
        }
        sw.finish().map_err(|e| Err::X(e.to_string()))?;
    }
    std::fs::rename(&tmp, out)?;
    Ok(())
}

/// render(doc, out): PDF beside `out` and its .assets folder are used when present
pub fn render(doc: &Value, out: &FsPath) -> R<()> {
    let pdf = with_suffix(out, ".pdf");
    let assets = with_suffix(out, ".assets");
    let pm = render_pixmap(doc, Some(&pdf), Some(&assets))?;
    save_png(&pm, out)
}

// ---------------------------------------------------------------- image helpers for OCR / crops
pub fn to_gray(pm: &Pixmap) -> image::GrayImage {
    let mut g = image::GrayImage::new(pm.width(), pm.height());
    for (px, d) in pm.data().chunks(4).zip(g.iter_mut()) {
        *d = ((19595 * px[0] as u32 + 38470 * px[1] as u32 + 7471 * px[2] as u32 + 0x8000) >> 16) as u8;
    }
    g
}
pub fn to_rgb(pm: &Pixmap) -> image::RgbImage {
    let mut g = image::RgbImage::new(pm.width(), pm.height());
    for (px, d) in pm.data().chunks(4).zip(g.chunks_mut(3)) { d.copy_from_slice(&px[..3]); }
    g
}
pub fn save_jpeg(im: &image::RgbImage, out: &FsPath, quality: u8) -> R<()> {
    let f = std::io::BufWriter::new(std::fs::File::create(out)?);
    let mut enc = image::codecs::jpeg::JpegEncoder::new_with_quality(f, quality);
    enc.encode_image(im).map_err(|e| Err::X(e.to_string()))
}
