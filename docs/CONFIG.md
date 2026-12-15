# Configuration

Nothing is tied to one machine. Every path, port and address is a setting with a neutral default.

## Server (`server/`), environment variables

| Variable | Default | Meaning |
|---|---|---|
| `INK_ROOT` | `~/ink-notes/notes` | where notes are stored (one folder per notebook folder, one `.json` per note) |
| `INK_STATIC` | `./web` | folder holding the web client |
| `INK_PORT` | `7790` | listen port |
| `INK_BIND` | `127.0.0.1` | listen address. Keep loopback and use a proxy/VPN, or `0.0.0.0` on a trusted LAN |
| `INK_CACHE` | `~/.cache/ink` | presence, command queue, uploads, LaTeX cache |
| `INK_CONFIG` | `~/.config/ink` | `devices.json` (paired device keys), `ink.env` |
| `INK_INBOX` | `~/ink-notes/inbox` | images shared to Ink from the tablet land here |
| `INK_APK` | `./android/app/build/outputs/apk/release/app-release.apk` | APK the app can self-update from |
| `FREELLM_ENV` | `$INK_CONFIG/ink.env` | KEY=value file with LLM provider keys (see `ink.env.example`) |
| `INK_OMNI_URL` | `http://127.0.0.1:20128/v1/chat/completions` | any OpenAI-compatible chat endpoint |
| `INK_ANNOUNCE_FILE` | unset | if set, pairing codes are written to this file |
| `INK_CAT`, `INK_FG`, `INK_DOUBT`, `INK_CLI`, `INK_RECALL_ROOT` | under `~/ink-notes`, `~/.config/ink`, `~/.cache/ink` | optional integrations with the author's other tools (study error log, a privacy classifier, an explainer CLI). Unset or missing = those features are skipped |

LLM keys (all optional, in `ink.env` or the process environment): `GROQ_API_KEY`, `GEMINI_API_KEY`..., `OPEN_ROUTER_API_KEY`,
`NVIDIA_API_KEY`, `LLM7_API_KEY`, `OMNIROUTE_API_KEY`. Without any key, sync / render / search still work; OCR and AI answers do not.

External programs used when present: `python3` (LaTeX via matplotlib, PDF outline), `pdftoppm` / `pdftotext` / `mutool` / `qpdf`
(PDF notes), `chromium` (web page to PDF), `ffmpeg` (audio). The page font is DejaVu Sans (`FONT_PATH` in `server/src/cfg.rs`).

## Reaching the server from the tablet

The server speaks plain HTTP on loopback by default. Pick one:

- **Same Wi-Fi, trusted network:** `INK_BIND=0.0.0.0`, app address `http://<computer-ip>:7790`.
- **VPN (Tailscale, WireGuard, ...):** bind to the VPN address or proxy to loopback; app address is the VPN name or IP.
- **HTTPS:** a reverse proxy (Caddy, nginx, `tailscale serve`) in front of `127.0.0.1:7790`.

**A proxy on the same machine must send `X-Forwarded-For`.** The server trusts callers on its own machine without a key and
uses that header to see the real caller behind a local proxy. A proxy that does not send it makes every request look local,
which turns the device key off. Caddy and `tailscale serve` send it by default. nginx needs
`proxy_set_header X-Forwarded-For $remote_addr;`. The header is ignored when it comes from any other machine.

Do not expose the port to the open internet.

## App (`android/`)

- **Settings > Sync > Laptop address** (pref `server`, default `http://localhost:7790`): the server URL.
- **Settings > Sync > Second address** (pref `serverFallback`, default empty): optional second address for the same server,
  tried when the first cannot be reached. Like `server`, it cannot be changed through the agent channel.
- Package id `home.sai.ink` and signing are in `android/app/build.gradle.kts`. The release build is signed with the debug key for
  sideloading; use your own keystore for distribution, and never commit it.
- `android/gradle.properties` has `org.gradle.java.home` set for one Linux distribution. Change or remove it for your JDK 21.

## Pairing

Requests from the server's own machine are trusted. Every other device needs a key:

1. In the app, enter the server address and start pairing (`POST /api/pair/start`).
2. The server makes a 6-digit code, valid 5 minutes, 5 tries. It is delivered by whichever of these is configured:
   `INK_ANNOUNCE_FILE` (written to that file), or `INK_TELEGRAM_TOKEN` + `INK_TELEGRAM_CHAT_ID` (sent to your chat).
   Set one of them before pairing.
3. Type the code in the app (`POST /api/pair/finish`). The server stores a random key in `$INK_CONFIG/devices.json` (mode 600) and
   the app sends it as `Authorization: Bearer <key>` from then on.

Delete a device's entry from `devices.json` to revoke it.

## Secrets checklist for forks

Never commit: `ink.env`, `devices.json`, keystores, `local.properties`. The `.gitignore` covers them.
