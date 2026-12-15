# Ink

Offline-first handwriting notes for Android tablets, with a self-hosted sync server that lets **Claude read, edit and drive your
notebook** through MCP.

You write on the tablet with a stylus. Notes are plain JSON files that sync to a small server on your own computer. Because the notes
live as files next to Claude Code, Claude can read your handwriting (transcribed), highlight a line, draw a diagram, add a page,
reorganise folders or open a note on the tablet, all from a chat.

```
 tablet (android/)  <--- sync, pairing key --->  ink-server (server/)  <--- MCP / CLI --->  Claude
 offline-first notes                             notes as JSON on disk                       mcp/  cli/
                                                 OCR, render, search, AI
 browser (web/) --------------------------------^
```

## What is in this repo

| Folder | What | Stack |
|---|---|---|
| `android/` | The tablet app: canvas, pen tools, PDF notes, web clips, audio, AI panel, sync | Kotlin, Jetpack Compose, androidx.ink |
| `server/` | Sync + render + OCR + search + agent-control server | Rust (no async runtime, single binary) |
| `web/` | Browser client (PWA) served by the server | Plain HTML/JS, one file |
| `mcp/` | MCP server exposing Ink to Claude | Python (`mcp` SDK) |
| `cli/` | `ink` command line client, also used by the MCP server | Python, stdlib only |
| `docs/` | Architecture, Claude integration, configuration, iPad port notes | |

## Quick start

1. **Server**

   ```bash
   cd server && cargo build --release
   INK_ROOT=~/ink-notes/notes INK_STATIC=../web ./target/release/ink-server
   ```

   It listens on `127.0.0.1:7790`. Open `http://localhost:7790` for the web client.
   To reach it from a tablet, either set `INK_BIND=0.0.0.0` on a trusted network or put a reverse proxy / VPN in front of it.
   See [docs/CONFIG.md](docs/CONFIG.md).

2. **App**

   ```bash
   cd android && ./gradlew assembleRelease
   ```

   Install the APK, open **Settings > Sync**, type your server address, then pair. The server prints a 6-digit pairing code
   (see [docs/CONFIG.md](docs/CONFIG.md#pairing)).

3. **Claude**

   ```bash
   cd mcp && uv venv -p 3.12 .venv && uv pip install --python .venv/bin/python mcp pillow
   claude mcp add --scope user ink -- "$PWD/.venv/bin/python" "$PWD/server.py"
   ```

   Then ask Claude things like "highlight the line about successive discounts in Quant/Percent 1".
   See [docs/CLAUDE_INTEGRATION.md](docs/CLAUDE_INTEGRATION.md).

## Documentation

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): components, note format, sync, auth
- [docs/CLAUDE_INTEGRATION.md](docs/CLAUDE_INTEGRATION.md): how Claude talks to Ink
- [docs/AGENT_CONTROL.md](docs/AGENT_CONTROL.md): the full op and command reference
- [docs/CONFIG.md](docs/CONFIG.md): every setting; nothing is hardcoded to one machine
- [docs/IPAD_PORT.md](docs/IPAD_PORT.md): what an iPad client needs to implement

## What is not in this repo

The author's personal build bundles a few closed-source pen-engine libraries and models (stroke prediction, a shape classifier)
taken from vendor apps. They cannot be redistributed, so they are left out. The app is written to run without them: every loader is
wrapped in a `try/catch` and falls back to the open path (androidx motion prediction, the built-in geometric shape recogniser).
The small Kotlin JNI declarations under `com.miui.*` / `com.xiaomi.*` are only bindings and do nothing without those libraries.

## Status

A personal project that is used daily, published so others can read, port and build on it. The Android package id is
`home.sai.ink`; change it in `android/app/build.gradle.kts` if you publish your own build.

## License

MIT, see [LICENSE](LICENSE). Third-party code keeps its own license: the Liquid Glass engine port
(`android/app/src/main/assets/licenses/`), Mozilla Readability (`android/app/src/main/assets/Readability.js`, Apache-2.0).
