#!/usr/bin/env python3
"""Ink MCP server (stdio): lets Claude drive the Ink notes app by talking.

Two layers:
  * CONTENT tools edit the note JSON on the laptop server (ink-rs agentctl.rs). They work with the app closed; the app picks the
    change up via sync and reloads the open note live.
  * APP tools run in the live app over the command channel and return its ack (ok/error + message).

Coordinates are PAGE UNITS: x runs 0..1000, y runs 0..1414 per page (a note's pages are stacked: document y = page*1414 + y).
Pass page=N (0-based) and give y relative to that page. ALWAYS locate things first: ink_render_page_png (image with a labelled
page-unit grid) and/or ink_inspect (elements with ids and boxes, OCR lines with boxes) before moving, highlighting or restyling.
"""
import json
import os
import subprocess
import sys
from pathlib import Path
from typing import Any

sys.path.insert(0, str(Path(__file__).parent))
import inklib as L  # noqa: E402
from mcp.server.mcpserver import Image, MCPServer  # noqa: E402

INK_CLI = os.environ.get("INK_CLI") or str(Path(__file__).resolve().parent.parent / "cli/ink")
mcp = MCPServer("ink", instructions=__doc__)

NOTE = "Note as 'Folder/Sub/Note name' (folder path + note name, e.g. 'Quant/Percentages 1')."
COORDS = "Page units: x 0..1000, y 0..1414 per page. page=N (0-based) makes y page-relative."


def _ref(note: str):
    return L.split(note.strip("/"))


def _apply(note: str, ops: list[dict]) -> dict:
    f, n = _ref(note)
    return L.ops(f, n, ops)


def _brief(r: dict) -> dict:
    return {"ok": r.get("ok"), "results": r.get("results"), "app_notified": r.get("app_notified"), "pages": r.get("pages")}


# ------------------------------------------------------------------ read / locate
@mcp.tool()
def ink_list(folder: str = "", tag: str = "") -> Any:
    """List folders and notes (name + modified time). folder filters to a folder and its subfolders; tag filters notes by tag."""
    out = []
    for x in L.call("GET", "api/tree"):
        if folder and x["folder"] != folder and not x["folder"].startswith(folder + "/"):
            continue
        notes = x["notes"]
        if tag:
            notes = [m for m in notes if tag in (L.call("GET", "api/note?" + _q(x["folder"], m["name"])).get("tags") or [])]
        out.append({"folder": x["folder"], "notes": [m["name"] for m in notes]})
    return out


def _q(f, n):
    import urllib.parse
    return urllib.parse.urlencode({"f": f, "n": n})


@mcp.tool()
def ink_read(target: str, all: bool = False) -> Any:
    """Compact text view of a note or whole folder: typed text lines with y positions, handwriting transcription, page count.
    Cheap (no images). Use ink_render_page_png when you need to SEE where things are."""
    cmd = [INK_CLI, "read", target] + (["--all"] if all else [])
    r = subprocess.run(cmd, capture_output=True, text=True)
    if r.returncode:
        raise L.InkError(r.stderr.strip() or "ink read failed")
    return json.loads(r.stdout)


@mcp.tool()
def ink_inspect(note: str, page: int | None = None) -> Any:
    """Structured map of a note for locating regions: every element (id, type, box [x0,y0,x1,y1] in DOCUMENT y, text, size, colour),
    OCR'd handwriting lines with boxes (page-relative y + page number), stroke count per page and overall stroke bbox, template, tags.
    Boxes here use document y (page*1414 + y). Pair with ink_render_page_png."""
    f, n = _ref(note)
    return L.inspect(f, n, page)


@mcp.tool()
def ink_render_page_png(note: str, page: int | None = 0, rect: list[float] | None = None, grid: int = 100, width: int | None = None) -> Image:
    """Render a note page (default page 0) or a sub-rectangle as an image with a LABELLED coordinate grid in page units
    (magenta numbers = x along the top, cyan numbers = y down the left, every `grid` units; grid=0 for a clean image).
    What you read off the grid is exactly what the edit tools take. rect=[x0,y0,x1,y1] zooms into a region (page-relative y when
    page is given). page=None renders the whole note stacked (labels are document y)."""
    f, n = _ref(note)
    path = L.render(f, n, page=page, rect=rect, width=width, grid=grid)
    return Image(path=path)


# ------------------------------------------------------------------ content edits
@mcp.tool()
def ink_apply_ops(note: str, ops: list[dict[str, Any]], dry_run: bool = False) -> Any:
    """Apply a list of content ops ATOMICALLY to a note (nothing is written if any op fails). Works with the app closed.
    Page units: x 0..1000, y 0..1414 per page; add "page": N to an op to make its y page-relative. Colours: '#rrggbb' or names.
    Ops:
     stroke {pts:[[x,y],...], color, width, t:'pen'|'hl'}                      freehand polyline
     rect|ellipse|circle|line|arrow|polyline|polygon  rect:[x0,y0,x1,y1] | cx,cy,r | x1,y1,x2,y2 | pts, color, width, fill, as:'object' (editable shape element instead of ink)
     highlight {rect|rects|match:'words', color:'#f6ca45', style:'highlight'|'underline'|'strike'}   match finds typed text and OCR'd handwriting
     text {x,y,text,size=28,color,font:'serif|monospace|cursive|sans-serif-condensed',align,w,h,kind:'sticky'}
     region.move {region,dx,dy | to:[x,y]}  region.scale {region,factor | sx,sy, origin:'center'|[x,y]}  region.delete {region}
     region.font {region,size|scale|delta,color,font,align}  region.recolor {region,color}  region.copy {region,dx,dy}  region.set {region,set:{field:value}}
       region = {rect:[x0,y0,x1,y1], page, match:'words', ids:[element ids], mode:'center'(default)|'inside'|'touch', types:['pen','hl','text','sticky','image','shape','table']}
     page.add {count,at} page.delete {page} page.move {from,to} page.duplicate {page} page.clear {page | all:true}
     page.template {page?, kind:'rule|grid|dot|blank|cornell|...', bg:'#hex' (paper colour), density, lw}
     note.set {tags|add_tags|remove_tags, fav}   json.set {path:'/tpl/bg', value}   inspect {page} / find {region} (read only)
    Returns per-op results (ids, counts, boxes). ink_undo restores the state before the last batch."""
    f, n = _ref(note)
    return L.ops(f, n, ops, dry=dry_run)


@mcp.tool()
def ink_draw(note: str, kind: str, spec: str | list[list[float]], page: int | None = None, color: str = "#f2f2f2", width: float = 3.0,
             fill: str | None = None, as_object: bool = False, dashed: bool = False) -> Any:
    """Draw a shape on a note. kind: rect | ellipse (spec = [x0,y0,x1,y1]), circle (spec = [cx,cy,r]), line | arrow (spec = [x1,y1,x2,y2]),
    polyline | polygon (spec = [[x,y],...] or 'x,y x,y ...'). Page units (x 0..1000, y 0..1414 per page; page=N makes y page-relative).
    Default is ink (strokes, like the pen); as_object=True makes an editable shape object instead. fill colours a rect/object.
    For anything freehand use ink_apply_ops with a 'stroke' op and many points."""
    op: dict[str, Any] = {"op": kind, "color": color, "width": width}
    if kind in ("rect", "ellipse"):
        op["rect"] = spec
    elif kind == "circle":
        op.update(dict(zip(("cx", "cy", "r"), spec)))
    elif kind in ("line", "arrow"):
        op.update(dict(zip(("x1", "y1", "x2", "y2"), spec)))
    else:
        op["pts"] = spec
    if page is not None:
        op["page"] = page
    if fill:
        op["fill"] = fill
    if as_object:
        op["as"] = "object"
    if dashed:
        op["ls"] = "dash"
    return _brief(_apply(note, [op]))


@mcp.tool()
def ink_highlight(note: str, rect: list[float] | None = None, match: str | None = None, page: int | None = None,
                  color: str = "#f6ca45", style: str = "highlight") -> Any:
    """Highlight a region of a note. Give rect=[x0,y0,x1,y1] (page units, page-relative y when page is set) OR match='some words' to
    highlight every typed-text element / OCR'd handwriting line containing it. style: highlight (marker) | underline | strike.
    Locate with ink_render_page_png / ink_inspect first."""
    op: dict[str, Any] = {"op": "highlight", "color": color, "style": style}
    if rect:
        op["rect"] = rect
    if match:
        op["match"] = match
    if page is not None:
        op["page"] = page
    return _brief(_apply(note, [op]))


@mcp.tool()
def ink_write_text(note: str, x: float, y: float, text: str, page: int | None = None, size: float = 28, color: str = "#f2f2f2",
                   font: str | None = None, align: str | None = None, width: float | None = None, sticky: bool = False) -> Any:
    """Write typed text onto a note at (x, y) = top-left of the text box (page units; page=N makes y page-relative). size is font size
    in page units (28 is body text). width optional box width (wraps). font: Android family name (serif, monospace, cursive,
    sans-serif-condensed, ...). sticky=True makes a sticky note. Returns the element id (use it with ink_region_edit ids)."""
    op: dict[str, Any] = {"op": "text", "x": x, "y": y, "text": text, "size": size, "color": color}
    for k, v in (("page", page), ("font", font), ("align", align), ("w", width)):
        if v is not None:
            op[k] = v
    if sticky:
        op["kind"] = "sticky"
    return _brief(_apply(note, [op]))


@mcp.tool()
def ink_region_edit(note: str, verb: str, rect: list[float] | None = None, match: str | None = None, ids: list[str] | None = None,
                    page: int | None = None, mode: str = "center", types: list[str] | None = None, args: dict[str, Any] | None = None) -> Any:
    """Edit everything inside a region of a note (strokes + elements). verb and args:
      move: {dx,dy} or {to:[x,y]}    scale: {factor} or {sx,sy}, origin:'center'|[x,y]    delete: {}
      font: {size | scale | delta, color, font, align}  (text elements only)    recolor: {color}    copy: {dx,dy}    set: {set:{field:value}}
    Region: rect=[x0,y0,x1,y1] (page units; page-relative y when page is set) and/or match='text' (typed text or OCR'd handwriting) and/or
    ids=[element ids from ink_inspect]. mode: center (item centre inside rect, default) | inside (fully inside) | touch (overlaps).
    types filters: pen, hl, text, sticky, image, shape, table. Locate the region first (ink_render_page_png / ink_inspect)."""
    region = L.region(rect=rect, page=page, match=match, mode=mode, types=types, ids=ids)
    return _brief(_apply(note, [{"op": "region." + verb, "region": region, **(args or {})}]))


@mcp.tool()
def ink_page(note: str, verb: str, args: dict[str, Any] | None = None) -> Any:
    """Page and paper operations. verb: add {count, at} | delete {page} | move {from,to} | duplicate {page} | clear {page | all:true} |
    template {page?, kind:'rule|grid|dot|blank|cornell|legal|calendar|weekly|todo|timetable', bg:'#hex' paper colour, density, lw}.
    Pages are 0-based. Strokes and objects move with their page."""
    return _brief(_apply(note, [{"op": "page." + verb, **(args or {})}]))


@mcp.tool()
def ink_undo(note: str) -> Any:
    """Undo the last agent edit batch on a note (restores the version saved right before it)."""
    f, n = _ref(note)
    return L.undo(f, n)


# ------------------------------------------------------------------ library
@mcp.tool()
def ink_folder(action: str, name: str, to: str | None = None, force: bool = False) -> Any:
    """Library folders on the server (the app syncs them). action: mkdir | rmdir | rename | move | ls.
    rmdir of a NON-EMPTY folder needs force=True and moves its notes to .trash (restorable with ink_note restore). rename/move need `to`
    (full new folder path). Nested paths ok: 'Quant/Algebra'."""
    if action == "mkdir":
        return L.folder("mkdir", name)
    if action == "rmdir":
        return L.folder("rmdir", name, force=force)
    if action in ("rename", "move"):
        return L.folder("rename", name, to=to)
    return L.folder("ls", name or "")


@mcp.tool()
def ink_note(action: str, note: str, to: str | None = None, template: str = "rule", paper: str = "#000000", tag: str | None = None,
             trash_id: str | None = None) -> Any:
    """Note management. action: new (empty note; template kind + paper colour) | move (to = 'Folder/New name' or 'Folder') | delete (to .trash) |
    tag (add `tag`) | trash (list deleted notes) | restore (trash_id from the list) | open (open it on the tablet now)."""
    ink = INK_CLI
    args = {"new": ["new", note, "--tpl", template, "--paper", paper], "move": ["mv", note, to or ""], "delete": ["rm", note],
            "tag": ["tag", note, tag or ""], "trash": ["trash"], "restore": ["restore", trash_id or ""], "open": ["open", note]}.get(action)
    if args is None:
        raise L.InkError("action: new | move | delete | tag | trash | restore | open")
    r = subprocess.run([ink] + args, capture_output=True, text=True)
    if r.returncode:
        raise L.InkError(r.stderr.strip() or "ink failed")
    return r.stdout.strip()


# ------------------------------------------------------------------ live app
@mcp.tool()
def ink_app_command(command: dict[str, Any], wait: int = 10) -> Any:
    """Run ONE command in the live Ink app and return its ack {ok, message, data}. Needs the app open in the foreground
    (long-poll channel; latency well under a second). Commands (field 'op'):
      state | ping | toast {text} | sync | open {f,n,page?,rect?} | home | settings.open {on}
      view {page | rect:[x0,y0,x1,y1](+page) | zoom | fit:'page'|'height'}   scroll/zoom the open note
      select {rect,page,view?}  lasso-select a region      selection.clear
      action {name, ...}  on the selection: delete duplicate copy cut paste group ungroup undo redo flipH flipV straighten toShapes
                          recolor{color} restyle{width,ls,opacity} rotate{deg} zoomToSelection addPage goPage{page} fit fitHeight zoom{zoom}
      tool {tool:'pen|hl|eraser|lasso|hand', color, width, hlColor, hlOpacity, penKind}
      pref.set {key,value} | pref.get {key} | pref.list | prefs {set:{k:v}}      ANY app preference by key (see pref.list)
      theme {mode:'dark|light|system', accent:'#hex'|'', surface:'#hex'|'', dynamic:bool}
      library.sort {by:'name|modified|created', foldersTop, view:'list|grid'}  folder.pin {folder,on}  folder.color {folder,color}  tag.color {tag,color}
      batch {ops:[...], stop_on_error}
    Unknown ops return ok=false 'unsupported'. Coordinates are page units."""
    r = L.app(command, wait=wait)
    return r.get("ack") or r


@mcp.tool()
def ink_set_pref(key: str, value: Any) -> Any:
    """Set ANY app preference by key (live; no APK needed). The stored type wins (bool/int/float/string/string-set); new keys take the
    JSON type. Use ink_app_command {op:'pref.list'} to see all keys and current values (e.g. theme, sort, foldersTop, listView, penColour,
    penSize, hlColour, hlOpacity, toolbarPos, lassoTargets, fingerMode, twoPage, keepScreenOn, haptics, stabLevel ...). Protected: pairing key, PIN, server."""
    r = L.app({"op": "pref.set", "key": key, "value": value})
    return r.get("ack") or r


@mcp.tool()
def ink_set_theme(mode: str | None = None, accent: str | None = None, surface: str | None = None, dynamic: bool | None = None) -> Any:
    """Change the app theme live. mode: dark | light | system. accent: '#rrggbb' primary colour ('' clears). surface: '#rrggbb' app
    background/paper-desk colour ('' clears). dynamic: False turns off Material You wallpaper colours so accent/surface are exact."""
    c: dict[str, Any] = {"op": "theme"}
    for k, v in (("mode", mode), ("accent", accent), ("surface", surface), ("dynamic", dynamic)):
        if v is not None:
            c[k] = v
    r = L.app(c)
    return r.get("ack") or r


@mcp.tool()
def ink_app_status() -> Any:
    """Is the app connected to the command channel (foreground, long-polling)? Plus recent command acks."""
    return L.status()


if __name__ == "__main__":
    mcp.run()
