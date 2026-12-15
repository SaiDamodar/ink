# How Ink works with Claude

Ink does not embed Claude in the app. Instead the notebook is made **reachable by an agent**: notes are JSON files on a machine
where Claude Code runs, and a small control surface lets Claude edit those files and drive the live app. Claude is the client;
Ink is the tool.

```
Claude Code ──stdio──> mcp/server.py ──HTTP──> ink-server :7790 ──┬─ (A) edits note JSON on disk ──sync──> app reloads the note
   (or the `ink` CLI)   (inklib.py)                              └─ (B) queues a command ──long-poll──> app runs it ──ack──> Claude
```

## Three ways Claude touches Ink

### 1. Reading (no app needed)

- `ink_list`, `ink_read`: folders, notes, typed text and the **handwriting transcription** the server produces about 20 seconds
  after you stop writing.
- `ink_inspect`: every element with its id and bounding box, plus OCR lines with boxes.
- `ink_render_page_png`: a rendered page image with a labelled coordinate grid, so Claude can *see* the page and name positions.

Since notes are plain files under `INK_ROOT`, Claude Code can also read them directly with its normal file tools.

### 2. Content ops (works with the app closed)

`POST /api/agent/ops {f, n, ops:[...]}`. The server applies a list of ops to the note JSON atomically: if one op fails, nothing is
written. The previous version is kept (`ink_undo` restores it). The file gets a new mtime, so the tablet treats it as an ordinary
edit from another device and merges it in.

MCP tools on this layer: `ink_apply_ops`, `ink_draw`, `ink_highlight`, `ink_write_text`, `ink_region_edit`, `ink_page`,
`ink_note`, `ink_folder`, `ink_undo`.

Examples of what a single op can do: draw a rectangle or arrow, highlight the line matching some words, write typed text, move or
recolour everything inside a region, add / delete / reorder pages, change the paper template, set tags.

### 3. App commands (app must be open)

`POST /api/agent/cmd {op, ...}`. While the app is in the foreground it holds a long-poll open on `GET /api/agent/next`. A queued
command reaches it in one network round trip, runs on the main thread, and the app posts an ack back.

MCP tools: `ink_app_command`, `ink_set_pref`, `ink_set_theme`, `ink_app_status`.

Examples: open a note at a page, scroll to a rectangle, select a region, switch tool or colour, change any preference, change the
theme, show a toast.

The design goal is **no new app build per new kind of change**: everything is data. A new behaviour is usually a preference or a
content op, not new app code.

## Coordinates

Page units, the same as the note JSON: x is `0..1000`, y is `0..1414` per page. Pages are stacked, so document y is
`page * 1414 + y`. Any op may carry `"page": N` (0-based) to make y page-relative. Claude is told (in the MCP server instructions)
to locate things first with `ink_render_page_png` or `ink_inspect` before editing.

## Setup

```bash
cd mcp
uv venv -p 3.12 .venv && uv pip install --python .venv/bin/python mcp pillow
claude mcp add --scope user ink -- "$PWD/.venv/bin/python" "$PWD/server.py"
```

Environment the MCP server and CLI read:

| Variable | Default | Meaning |
|---|---|---|
| `INK_SERVER` | `http://127.0.0.1:7790` | where ink-server listens |
| `INK_ROOT` | `~/ink-notes/notes` | notes folder (must match the server's) |
| `INK_CLI` | `../cli/ink` | path of the `ink` CLI |

Requests from the server's own machine need no key. That is why the MCP server runs next to ink-server. Remote devices must pair.

Any MCP client works the same way; nothing here is specific to Claude Code beyond the `claude mcp add` line.

## The in-app AI is a different thing

The app's own AI features (ask about a circled region, chat with a note, quiz, flashcards, auto-name, podcast summary) call
`/api/magic`, `/api/chat`, `/api/quiz` and friends on your server. The server answers them with whichever LLM providers you gave it
keys for (`server/src/llm.rs`: Groq, Gemini, an OpenAI-compatible local router, OpenRouter). Those calls do not go through Claude.
Point `INK_OMNI_URL` at any OpenAI-compatible endpoint to use a model of your choice.

## Full reference

[AGENT_CONTROL.md](AGENT_CONTROL.md) lists every op, every app command and the channel protocol.
