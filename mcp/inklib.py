"""Shared client for the Ink agent-control API (ink-rs src/agentctl.rs). Used by the `ink` CLI and by server.py (MCP).

Coordinates everywhere are PAGE UNITS: x 0..1000, y 0..1414 per page; a note's pages are stacked, so document
y = page*1414 + y. Pass page=N (0-based) to make y page-relative.
"""
import io
import json
import os
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

BASE = os.environ.get("INK_SERVER", "http://127.0.0.1:7790")
ROOT = Path(os.environ.get("INK_ROOT", str(Path.home() / "ink-notes/notes")))
PAGE_W, PAGE_H = 1000, 1414


class InkError(Exception):
    pass


def call(method, path, body=None, want_bytes=False, timeout=70):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + "/" + path, data=data, method=method, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            out = r.read()
    except urllib.error.HTTPError as e:
        msg = e.read().decode(errors="ignore")
        try:
            msg = json.loads(msg).get("error", msg)
        except ValueError:
            pass
        raise InkError(f"{e.code} {msg}")
    except urllib.error.URLError as e:
        raise InkError(f"ink server unreachable at {BASE}: {e.reason}")
    if want_bytes:
        return out
    try:
        return json.loads(out)
    except ValueError:
        return out.decode(errors="ignore")


def split(ref):
    if "/" not in ref:
        raise InkError(f"expected FOLDER/NOTE, got {ref!r}")
    f, _, n = ref.rpartition("/")
    return f, n


def ops(f, n, op_list, dry=False):
    """Apply a list of content ops atomically to a note (server side; works with the app closed)."""
    if isinstance(op_list, dict):
        op_list = [op_list]
    return call("POST", "api/agent/ops", {"f": f, "n": n, "ops": op_list, "dry_run": dry})


def app(cmd, wait=10):
    """Run a command in the live app and return its ack: {ok, ack:{ok,message,data}, connected}."""
    return call("POST", "api/agent/cmd", {**cmd, "wait": wait}, timeout=wait + 15)


def status():
    return call("GET", "api/agent/status")


def folder(op, name, **kw):
    return call("POST", "api/agent/folder", {"op": op, "name": name, **kw})


def inspect(f, n, page=None):
    op = {"op": "inspect"}
    if page is not None:
        op["page"] = page
    return ops(f, n, [op])["results"][0]


def undo(f, n):
    """Restore the newest saved version (the state before the last agent batch)."""
    q = urllib.parse.urlencode({"f": f, "n": n})
    vs = call("GET", "api/versions?" + q)
    if not vs:
        raise InkError("no saved versions for this note")
    return call("POST", "api/versions/restore", {"f": f, "n": n, "id": vs[0]["id"]}) | {"restored": vs[0]["id"]}


def region(rect=None, page=None, match=None, mode=None, types=None, ids=None):
    r = {}
    if rect is not None:
        r["rect"] = rect
    if page is not None:
        r["page"] = page
    if match:
        r["match"] = match
    if mode:
        r["mode"] = mode
    if types:
        r["types"] = types
    if ids:
        r["ids"] = ids
    return r


def render(f, n, page=None, rect=None, width=None, grid=100, out=None):
    """Render a note page (or a rect of it) to a PNG file with a labelled coordinate grid (page units) and return the path.
    Labels are in page units, so what you read off the image is what ops take. grid=0 for no overlay."""
    from PIL import Image, ImageDraw, ImageFont
    q = {"f": f, "n": n}
    if page is not None:
        q["page"] = page
    if rect:
        q["rect"] = ",".join(str(v) for v in rect)
    if width:
        q["w"] = width
    png = call("GET", "api/agent/render?" + urllib.parse.urlencode(q), want_bytes=True)
    im = Image.open(io.BytesIO(png)).convert("RGB")
    if grid:
        x0, y0, x1, y1 = (rect if rect else [0, 0, PAGE_W, PAGE_H])
        if page is None and not rect:   # whole note: labels are document y
            y1 = im.height * PAGE_W / im.width
        sx = im.width / (x1 - x0)
        d = ImageDraw.Draw(im, "RGBA")
        try:
            font = ImageFont.truetype("/usr/share/fonts/TTF/DejaVuSans.ttf", max(10, im.width // 80))
        except OSError:
            font = ImageFont.load_default()
        step = grid
        gx = int(x0 // step + 1) * step if x0 % step else int(x0)
        while gx <= x1:
            px = (gx - x0) * sx
            d.line([(px, 0), (px, im.height)], fill=(255, 0, 255, 70), width=1)
            d.text((px + 2, 2), str(gx), fill=(255, 0, 255, 230), font=font)
            gx += step
        gy = int(y0 // step + 1) * step if y0 % step else int(y0)
        while gy <= y1:
            py = (gy - y0) * sx
            d.line([(0, py), (im.width, py)], fill=(0, 200, 255, 70), width=1)
            d.text((2, py + 1), str(gy), fill=(0, 200, 255, 230), font=font)
            gy += step
    path = Path(out) if out else Path(f"/tmp/ink-view-{n.replace(' ', '_')}-{page if page is not None else 'all'}.png")
    im.save(path)
    return str(path)


def read_note(f, n):
    p = ROOT / f / f"{n}.json"
    if not p.exists():
        raise InkError(f"no note {f}/{n}")
    return json.loads(p.read_text())
