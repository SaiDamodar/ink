# Agent control (talk to Ink)

Goal: Claude (Claude Code on the laptop) edits notes and drives the app by talking, with **no new APK per new kind of change**.
Everything is data: JSON ops sent to the laptop server (`ink-rs`, `src/agentctl.rs`), which either edits the note JSON itself or
forwards a command to the live app (`AgentControl.kt`). Tools: the `ink` CLI and the `ink` MCP server (`mcp/`).

```
Claude --MCP/CLI--> ink-server :7790 --(A) content ops: edit note JSON on disk --> app gets it via normal sync (open note reloads live)
                                      \--(B) app commands: queue --long-poll--> app executes --ack--> server --> Claude
```

## Coordinates
Page units, like the note JSON: x 0..1000, y 0..1414 per page. Pages are stacked, so document y = `page*1414 + y`.
Any op may carry `"page": N` (0-based) and then its y values are page-relative. Locate things first: `ink view NOTE --page 0`
(PNG with a labelled grid in page units), `ink inspect NOTE` (elements with ids/boxes, OCR lines with boxes).

## A. Content ops (`POST /api/agent/ops {f, n, ops:[...]}`, CLI `ink op`)
Applied to a copy of the note JSON under the server's note lock; if any op fails nothing is written (`400 {"error":"op 2 (region.move): ..."}`).
On success: the previous state is copied to `<note>.versions/<timestamp>.json` (`ink undo` restores it), the file is written atomically
with a new mtime, so the app's 3-way merge (`.bases/`) treats it as an ordinary edit from another device. If the app is connected a
`sync` command is pushed so it pulls within a fraction of a second; an open note reloads through `Editing.remoteUpdate`.
Works with the app closed.

| op | fields |
|---|---|
| `stroke` (`draw`) | `pts` `[[x,y],...]` or `"x,y x,y"`, `color`, `width`, `t:"pen"\|"hl"`, `ls:"dash"\|"dot"` |
| `rect` `ellipse` `circle` `line` `arrow` `polyline` `polygon` (or `shape` + `kind`) | `rect:[x0,y0,x1,y1]` / `x,y,w,h` / `cx,cy,r\|rx,ry` / `x1,y1,x2,y2` / `pts`; `color`, `width`, `fill`, `ls`, `as:"object"` (editable shape element instead of ink strokes) |
| `highlight` | `rect` / `rects` / `match:"words"` (typed text elements + OCR lines), `color` (`#f6ca45`), `style:"highlight"\|"underline"\|"strike"`, `pad`, `blend` |
| `text` (`write`) | `x,y,text,size(28),color,font` (Android family), `align`, `w,h`, `kind:"sticky"`, `bg`, `rot`, `link` |
| `region.move` | `dx,dy` or `to:[x,y]` (+`page`) |
| `region.scale` | `factor` or `sx,sy`, `origin:"center"\|[x,y]` (default: top-left of the selection) |
| `region.font` | `size` / `scale` / `delta`, `color`, `font`, `align` (text + sticky only) |
| `region.recolor` `region.copy` `region.delete` `region.set` | `color` / `dx,dy` / - / `set:{field:value}` (null removes the field) |
| `page.add` `page.delete` `page.move` `page.duplicate` `page.clear` | `count,at` / `page` / `from,to` / `page` / `page` or `all:true`. Strokes, elements, marks, tabs, OCR, per-page templates and PDF page maps follow their page |
| `page.template` | `page?`, `kind`, `bg` (paper colour), `density`, `lw`, `date` |
| `note.set` | `tags`, `add_tags`, `remove_tags`, `fav`, `cover`, `lang` |
| `json.set` | `path` (JSON pointer, e.g. `/tpl/bg`), `value` - escape hatch for any note field |
| `inspect` `find` | read only: map of the note / items matched by a region |

`region` = `{rect:[x0,y0,x1,y1], page, match:"text", ids:[...], mode:"center"|"inside"|"touch", types:["pen","hl","text","sticky","image","shape","table",...]}`.
`mode` default `center` (item box centre inside the rect; `touch` when only `match` is given). Colours: `#rrggbb` or red/green/blue/yellow/orange/purple/pink/white/black/grey/cyan.

Examples
```
ink draw "Quant/Percent 1" rect 100,200,400,320 --color red --page 0
ink highlight "Quant/Percent 1" --match "successive discount" --color yellow
ink write "Quant/Percent 1" 80 1300 "Revise this" --size 36 --color "#ff7eb6" --page 0
ink region "Quant/Percent 1" font --rect 0,400,1000,700 --page 0 --size 40
ink region "Quant/Percent 1" move --rect 100,200,400,320 --page 0 --dx 0 --dy 300
ink op "Quant/Percent 1" '[{"op":"page.add"},{"op":"page.template","bg":"#fffdf5","kind":"grid"}]'
ink undo "Quant/Percent 1"
```

## B. App commands (`POST /api/agent/cmd {op, ..., wait}` -> ack, CLI `ink app`)
Executed by the foreground app on the main thread; unknown ops answer `{"ok":false,"message":"unsupported op ..."}`.
`state` `ping` `toast{text}` `sync` `reload` `open{f,n,page?,rect?}` `home` `settings.open{on}`
`view{page|rect|zoom|fit}` `select{rect,page,view?}` `selection.clear`
`action{name,...}` on the selection: `delete duplicate copy cut paste group ungroup undo redo flipH flipV straighten toShapes recolor{color} restyle{width,ls,opacity} rotate{deg} zoomToSelection addPage goPage{page} fit fitHeight zoom{zoom} clearSelection`
`tool{tool:pen|hl|eraser|lasso|hand, color, width, hlColor, hlOpacity, penKind}`
`pref.set{key,value}` `pref.get{key}` `pref.list` `prefs{set:{k:v}}` - any SharedPreferences key; the stored type wins, so existing getters never break; keys `deviceKey pinSalt pinHash appLock server serverFallback` are protected. Home re-reads sort/view/foldersTop immediately; other prefs apply on next use.
`theme{mode:dark|light|system, accent:"#hex", surface:"#hex", dynamic:bool}` (stored as prefs `agent.accent`, `agent.surface`, `agent.dynamic`; `AgentTheme.apply` wraps the Material scheme)
`library.sort{by:name|modified|created, foldersTop, view:list|grid}` `folder.pin{folder,on}` `folder.color{folder,color}` `tag.color{tag,color}`
`batch{ops:[...], stop_on_error}` -> ack `data` is the list of acks.

Adding a new kind of app change later: usually `pref.set` (if the app reads a pref) or a content op. Only a genuinely new live behaviour needs a new `when` branch in `AgentControl.execute`.

## C. Library ops (`POST /api/agent/folder {op,name,to?,force?}`, CLI `ink folder`)
`mkdir`, `rmdir` (non-empty needs `force:true` -> notes go to `.trash`, restorable with `ink restore ID`), `rename`/`move` (folder path, notes follow), `ls`.
Note-level mkdir/mv/rm/new/tag are the existing CLI commands. Pin/colour/sort are device-local app ops (B).

## Channel protocol
* `GET /api/agent/next?after=SEQ&wait=25` - long-poll. Returns at once if a command with seq > `after` is queued, else holds up to `wait`
  seconds (max 30) and returns `{"seq":N,"cmds":[]}`. `{"seq","cmds":[{id,seq,at,op,...}]}`; the app sets `after=seq` and re-polls immediately.
  seq starts at the server wall clock in ms (monotonic across restarts). Commands older than 2 minutes are dropped.
* `POST /api/agent/ack {id, ok, message, data}` - posted by the app after executing each command.
* `POST /api/agent/cmd {op, ..., wait:10}` - from Claude; queues and blocks until the ack (or `wait` seconds) and returns
  `{"ok","id","ack","connected"}`; on timeout `{"ok":false,"error":"no ack ... app not connected ..."}`.
* `GET /api/agent/status` - `{connected, last_poll_age_s, queued, recent_acks}`. "connected" = polled in the last 12 s.
* Latency: the server wakes the held request via a condvar the instant a command is queued, so delivery is one LAN/tailnet round trip
  (tens of ms) instead of the old 8 s poll.
* Only while the activity is STARTED (`repeatOnLifecycle`), reconnect with exponential backoff 1 s..30 s; no service, no background work.
* Old builds keep working: `POST /api/command` (used by `ink open`) is mirrored into the agent queue and, when no new-build app is
  connected, also written to the legacy file queue that `GET /api/command` drains. A new app against an old server (404 on `/api/agent/next`)
  falls back to the 8 s legacy poll.

## Files
* app: `AgentControl.kt` (channel, executor, `AgentTheme`), small hooks in `MainActivity.kt` (App loop/host, theme wrap, Home `remember` keys, editor handle) and `NoteCanvas.kt` (`selectWorldRect`, `showWorldRect`)
* server: `server/src/agentctl.rs` (+ route lines in `http.rs`, `mod` in `main.rs`)
* tools: `cli/ink`, `mcp/{inklib.py,server.py}`
