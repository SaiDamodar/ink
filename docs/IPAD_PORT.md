# Porting the client to iPad

The Android app is one client of an open HTTP API. An iPad app does not need to share any code with it: implement the same note
format and the same few endpoints, and it will sync with the same server, the web client and Claude.

## What to reuse as-is

- **Server, web client, MCP server, CLI**: unchanged. They are platform-neutral.
- **Note JSON format**: keep it byte-compatible. Unknown fields must be preserved when saving, so a client that does not support
  tables (for example) does not delete them.
- **Agent control**: implementing the command channel gives Claude control of the iPad app for free.

## What to build

| Area | Android today | iPad equivalent |
|---|---|---|
| Ink input and rendering | androidx.ink (`InProgressStrokesView`), custom canvas | PencilKit for a fast start, or a Metal canvas for full control of the stroke format |
| Stroke prediction / low latency | androidx motion prediction | `UITouch` predicted and coalesced touches |
| Shape snap | geometric recogniser in `Shapes.kt` | port the same geometry; it has no Android dependency |
| Handwriting recognition on device | ML Kit digital ink (optional) | Vision / PencilKit recognition (optional; the server already transcribes) |
| PDF pages | `PdfRenderer` | PDFKit |
| Document scan, background removal | ML Kit | VisionKit, Vision |
| Storage | JSON files in app storage | same, in the app container |
| UI | Jetpack Compose + AGSL glass shaders | SwiftUI; Metal shaders if you want the glass look |

## Minimum viable client, in order

1. **Model**: parse and write the note JSON. Page units: 1000 x 1414 per page, pages stacked. See `Model.kt`.
2. **Canvas**: draw `strokes` (points with pressure, colour, width, pen or highlighter) and the paper template. Add pen, highlighter,
   eraser, lasso.
3. **Pairing**: `POST /api/pair/start {device}`, then `POST /api/pair/finish {code}` returns `{key}`. Store it in the Keychain
   and send `Authorization: Bearer <key>`.
4. **Sync**: `GET /api/tree`, `GET /api/note`, `PUT /api/note?...&base=<mtime>`, adopt `merged` when returned. Keep a dirty flag and
   the last synced mtime per note. See "Sync" in [ARCHITECTURE.md](ARCHITECTURE.md) and `Sync.kt`.
5. **Elements**: typed text, images, shapes. Then PDF notes, tables, audio.
6. **Agent channel**: long-poll `GET /api/agent/next?after=SEQ&wait=25`, execute, `POST /api/agent/ack`. Start with `ping`, `open`,
   `sync`, `toast`, `view`. See [AGENT_CONTROL.md](AGENT_CONTROL.md).
7. **AI panel**: plain HTTP calls to `/api/magic/stream` and `/api/chat/stream` (server-sent events).

## Things that will bite

- **Stroke ids and element ids** must be stable and unique; the server merge works by id.
- **Never rewrite a note from a lossy model.** Round-trip unknown JSON fields.
- **mtime is the sync version.** Send the `base` you last synced from, not the current time.
- **App Transport Security** blocks plain HTTP by default on iOS. Either serve HTTPS (`tailscale serve`, Caddy) or add an ATS
  exception for your server's host.
- **Background limits**: sync on foreground and on save; do not rely on long-running background work.
- **Server address is user input.** Do not hardcode one; the Android app keeps it in a preference.

## Testing against a real server

```bash
cd server && cargo build --release
INK_ROOT=/tmp/ink-test INK_STATIC=../web INK_ANNOUNCE_FILE=/tmp/ink-code ./target/release/ink-server
```

Create notes in the web client at `http://localhost:7790`, pair the iPad (the code is written to `/tmp/ink-code`;
without `INK_ANNOUNCE_FILE` it is printed in the server log instead), and compare what your client renders with `GET /api/agent/render?f=<folder>&n=<note>&page=0`.
