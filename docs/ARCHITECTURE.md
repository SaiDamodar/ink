# Architecture

## Components

| Part | Role |
|---|---|
| `android/` | Offline-first client. Owns the pen experience. Keeps every note locally and syncs when the server is reachable |
| `server/` | Source of truth on your computer. Stores notes as files, merges edits, renders pages, transcribes handwriting, searches, answers AI requests, relays agent commands |
| `web/` | Second client in the browser, same HTTP API as the app |
| `mcp/`, `cli/` | Agent and command-line clients of the same server |

The server is a single Rust binary with a thread-per-request HTTP server, no database and no async runtime. State is files.

## Note format

One note = one JSON file at `INK_ROOT/<folder>/<name>.json`. Binary attachments (PDF pages, images, audio) are stored next to it
and fetched through `/api/asset` / `/api/pdf`.

Coordinates are **page units**: a page is `1000` wide and `1414` tall (A4 ratio). Pages are stacked vertically, so a point on page
`p` has document `y = p * 1414 + y_on_page`. Every client scales page units to its own screen.

Main fields (see `android/app/src/main/java/home/sai/ink/Model.kt`, the authoritative definition):

| Field | Content |
|---|---|
| `pages` | page count |
| `tpl`, `ptpl` | paper template for the note / per page: `kind` (blank, rule, grid, dot, cornell, ...), `bg`, `density`, `lw` |
| `strokes` | ink: `pts` (x, y, pressure triples), `c` colour, `w` width, `t` tool (`pen`, `hl`), optional line style |
| `elements` | typed text, sticky notes, images, shapes, tables, connectors, LaTeX, links; each has an `id`, `type`, position, size |
| `ocr` | transcription lines with page and bounding box (written by the server) |
| `tags`, `tabs`, `outline`, `marks` | organisation |
| `recordings`, `transcript` | audio recordings tied to stroke times, and their speech-to-text |
| `pdf`, `pmap` | for PDF-backed notes: source file and page map |

## Sync

Offline-first with a 3-way merge on the server.

1. `GET /api/tree` lists folders and notes with their server mtime.
2. For a note that is newer on the server and clean locally, the app does `GET /api/note?f=&n=` and replaces its copy.
3. For a locally edited note the app does `PUT /api/note?f=&n=&base=<mtime it last synced from>`.
   - Server copy unchanged since `base`: the upload is stored, new mtime returned.
   - Server copy moved on: the server merges (it keeps the `base` snapshot under `.bases/`) and returns `merged`, which the app
     adopts. Strokes and elements merge by id, so edits made on two devices both survive.
4. Deletes go to `.trash` and can be restored. Previous versions are kept under `<note>.versions/`.

Retries use exponential backoff with jitter. Large files go through `/api/upload` with resumable status.

## Auth

- Requests from the server's own addresses are trusted (that is how the CLI, MCP server and a local browser work).
  `X-Forwarded-For` is honoured only from a proxy on the same machine; see [CONFIG.md](CONFIG.md#reaching-the-server-from-the-tablet).
- Every other request to `/api/*` needs `Authorization: Bearer <device key>`. Keys are issued by pairing with a 6-digit code
  (see [CONFIG.md](CONFIG.md#pairing)) and stored in `devices.json`.
- Only `/api/version`, `/api/pair/start`, `/api/pair/finish` are public.

## Server pipeline

- **Render** (`render.rs`): draws a note page to PNG with tiny-skia. Used for thumbnails, the agent's page view and OCR input.
- **Transcription** (`ocr.rs`): about 20 seconds after a note stops changing, the rendered page goes to a vision LLM; the text and
  line boxes are written back into the note's `ocr` field. This is what makes handwriting searchable and readable by Claude.
- **Search** (`search.rs`): names, typed text and transcriptions; plain or regex.
- **AI endpoints** (`ocr.rs`, `llm.rs`): `magic` (explain a circled region), `chat`, `quiz`, `autoname`, `podcast`, `transcribe`.
  Provider ladder with per-provider quota tracking and cooldown.
- **Agent control** (`agentctl.rs`): op engine on note JSON plus the command channel to the live app.
  See [CLAUDE_INTEGRATION.md](CLAUDE_INTEGRATION.md).
- **Web clip** (`web.rs`): fetches a page with SSRF guards and extracts readable HTML so a web page can become a note.

## HTTP API surface

`/api/version` `/api/pair/*` `/api/tree` `/api/note` `/api/folder` `/api/move` `/api/delete` `/api/rmdir` `/api/trash`
`/api/restore` `/api/versions` `/api/versions/restore` `/api/asset` `/api/pdf` `/api/upload` `/api/upload/status` `/api/search`
`/api/transcript` `/api/outline` `/api/timeline` `/api/replay` `/api/latex` `/api/clip` `/api/inbox` `/api/todos` `/api/presence`
`/api/magic` `/api/magic/stream` `/api/chat` `/api/chat/stream` `/api/quiz` `/api/autoname` `/api/ai*` `/api/podcast*`
`/api/transcribe` `/api/agent/*` `/api/diag`

Routes are in `server/src/http.rs`. `ink-server --selftest` exercises most of them against a temporary folder.

## Android app map

| File | What |
|---|---|
| `MainActivity.kt` | home / library, settings, editor host |
| `NoteCanvas.kt` | the drawing surface: input, rendering, selection, gestures |
| `Model.kt`, `Store.kt` | note model and on-device storage |
| `Sync.kt` | HTTP client, sync loop, preferences |
| `AgentControl.kt` | command channel client and executor |
| `AiPanel.kt`, `AiTools.kt` | in-app AI features |
| `lg/` | Liquid Glass UI engine (AGSL shaders), port of an MIT-licensed kit |
| `Shapes.kt`, `Snap.kt`, `Stabilize.kt` | open shape recognition and stroke smoothing |
