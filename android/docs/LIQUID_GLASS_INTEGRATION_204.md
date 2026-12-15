# Ink 2.0.4: Liquid Glass port integrated app-wide

versionCode 83 / versionName 2.0.4. Branch `v2-lg`. Builds (`assembleRelease` rc=0); **nothing was run on a device**.

## How it is wired

- `InkGlassApp` (Glass.kt) wraps the whole app in `MainActivity.setContent`: one `LiquidGlassRoot` with **no source**. It only
  hosts the in-window overlays (`LgOverlayHost`) and the toaster for everything outside a screen root (editor, lock screen).
- `InkGlassScreen` = one `LiquidGlassRoot` per screen that has Compose content to bend, and `LocalGlassLive = true`:
  - **Home / folder view / search overlay**: the grid (or bin list) is the `LiquidGlassSource`; HomeBar, FAB, the New/View/Tags
    popups, tile ⋯ menus, search field and every dialog/menu/sheet opened from them bend it.
  - **Settings hub**: the section `LazyColumn` is the source; the section title bar, the list pane and settings dialogs bend it.
  - The lg gallery (long-press version) keeps its own root; it now opens in an overlay instead of a Dialog window.
- `lg/LgRoot.kt`: new `LocalLgInSource`, set by `LiquidGlassSource`; `liquidGlass` reads it and draws the fallback inside a
  source (glass there would sample the capture it belongs to). One capture per root.

## Glass.kt adapters (public names/signatures unchanged; ~100 call sites untouched)

| Ink name | Now |
|---|---|
| `Modifier.glass` | `liquidGlass` clear, still (no swell/pull) when live; else tint + rim + highlight fallback |
| `Modifier.glassControl`, `GlassIconButton` | `liquidGlass` button glass (swell, press glow) when live |
| `GlassButton`, `TextButton`, `Button`, `FilledTonalButton`, `OutlinedButton` | lg `GlassButton` (primary = tinted white) when live |
| `GlassPane`, `GlassSurface`, menus, popovers, sheets | `lgSurfaceGlass` (kit surface: frost 10.25, tint .6, layered shadow) when live (`Modifier.glassSurface`) |
| `Dialog` (new shadow of ui.window.Dialog), `GlassDialog`, `AlertDialog`, `CompactDialog` | `LgOverlay` entry: dim + rise 0.94→1, Back / outside tap per `DialogProperties`, IME + system-bar padding |
| `DropdownMenu`, `GlassMenu`, `GlassPopover` | `LgOverlay` menu anchored to the caller's parent bounds, flips above when no room, grow spring |
| `ModalBottomSheet` | `LgOverlay` sheet: rises from the bottom, drag handle down or tap outside to close (`sheetState` now optional, unused) |
| `Popup` (new shadow of ui.window.Popup) | `LgOverlay` entry placed like the platform popup (FAB fan, lasso hint) |
| `GlassPopupOverlay`, `GlassAnchoredMenu` | moved into the root's `LgOverlay` host |
| `Switch`, `Checkbox` | lg `GlassSwitch` (Md) / `GlassCheckbox` (Md); a display-only one (null callback) keeps the passive pill so the row gets the tap |
| `Slider` | lg `GlassRangeSlider` (steps → step, `onValueChangeFinished` on finger up); the hue bar (transparent track) stays Material |
| `GlassTabs` | lg `GlassTabs` (travelling lens); `itemWidth` ignored, `fill` centres it |
| `GlassActionButton`, `GlassSlideToConfirm`, `GlassSelect` | lg `GlassActionButton`, `GlassSlideToConfirm`, `LgSelect` |
| `GlassToasts` / `GlassToast` / `GlassToaster` | `LgToast` queue + `LgToaster` (bottom centre, 3); Undo is an `LgToastAction` |
| `glassTile`, `GlassCard` (grid tiles, settings groups) | **static** lg card fallback (#282828 @ .85 + hairline), no shader per tile |

Files whose explicit `import androidx.compose.ui.window.Dialog` / `Popup` (or fully-qualified calls) were removed so the
shadows apply: CanvasOverview, ColorManage, ColorPicker, ExportDialog, Eyedropper, Flashcards, GoToPageDialog, ImageClip,
LinkDialog, MainActivity, PageDialogs, QuickControls, SelectionControl, ToolboxSettings, SettingsHub, HomeExtras, QuickNav.

## What stays on the fallback, and why

- **Editor** (toolbars, panels, AI panel host, page overview, every editor dialog/menu/sheet): the canvas is an AndroidView, nothing
  to capture. They are `InkGlassApp` overlays and draw the tinted fallback with rim + highlight, with the same in-window motion.
- **Inside a source** (home tiles, badges, chips, settings rows/groups): static path, by rule (one capture, no shader per tile).
- ~~Home dialogs after the Scaffold / toasts: fallback~~ fixed in 2.0.6, see below.
- `OutlinedTextField`, `GlassSearch`, `GlassAccordionItem`, `GlassBadge`, chips: kept as Ink composables (their bodies use `glass()`,
  so they bend when live); `GlassInput`/lg `GlassSearch`/`GlassAccordion` take different models (layers, items) and were not forced in.
- API < 33: everything falls back (lg rule).

## Removed dependencies

- `io.github.kyant0:backdrop:2.0.1` (Kyant lens) — replaced by `liquidGlass`.
- `dev.chrisbanes.haze:haze:1.7.3` — `HazeState`/`rememberHazeState` are now an empty token in Glass.kt so the `haze` parameters compile.

## Check on device

1. Home: bar/FAB/popups bend the grid while scrolling; 120 Hz scroll with many tiles (tiles must stay static).
2. Every dialog: Back, outside tap, IME lift (rename, password), nested dialogs, AgentControl-driven settings still apply.
3. Menus anchored right (tile ⋯, page-overview filter, editor menus), flip near the bottom, close on outside tap.
4. Sheets (AI tools, stickers, web card, transcript): open, drag-close, content scroll.
5. Settings: switches/sliders drive prefs; narrow-mode section transition (two sources for ~300 ms); undo toasts; lock pill; volume-key page turns; logo red when disconnected.
6. `LgSelfCheck.report` / `LgShaderRepo.problems` for AGSL compile errors.

## 2.0.6: app-root overlays bend the screen showing

versionCode 85 / versionName 2.0.6. The app root (`InkGlassApp`) is `LiquidGlassRoot(lendScreens = true)`: it provides an
`LgScreens` registry (`lg/LgRoot.kt`); every other `LiquidGlassRoot` inside (each `InkGlassScreen`, the lg gallery) registers on
enter, unregisters on dispose. The app root's `LgOverlayHost` is composed with `LocalLgRoot = screens.active` (newest root alive)
and `LocalGlassLive = true`, so toasts and the rename / move / tags / colour dialogs composed in `HomeScreen`'s tail (and any other
app-root overlay) refract home, folder, search or settings. No screen root (editor, lock screen): `active` is null, the overlays get
the app root (no source) and draw the tinted fallback as before. No capture added: they read the screen root's existing layer
(window coordinates, so no offset change). During an `AnimatedContent` switch the incoming screen is active.

Check on device: toast (e.g. delete note → Undo) over home, a folder, search, settings; rename/move/tags from a tile ⋯ menu;
toast over the editor stays tinted; switching screens while a toast is up (it falls back / re-targets without a crash).
