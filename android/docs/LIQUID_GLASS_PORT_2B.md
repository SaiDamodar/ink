# Liquid Glass port, phase 2B: popups, menus, select, dialog, toast

Source: Liquid Glass UI (React/WebGL2, MIT, (c) 2026 Bilal Abdullah Gürşen), `src/components/liquid-glass/`
`glass-popup.tsx`, `glass-popover.tsx`, `glass-menu.tsx`, `glass-dropdown-menu.tsx`, `glass-select.tsx`,
`glass-dialog.tsx`, `glass-toast.tsx`. Built on the phase-1 engine (see `LIQUID_GLASS_PORT.md`).

## API

```kotlin
LiquidGlassRoot { ... }                      // now also hosts LgOverlayHost (all overlays below compose there)

// Popover (morph: the control becomes the surface)
LgPopover("Details", over = LgOver.Center) { LgPopoverTitle("Title"); LgPopoverDescription("..."); LgPopoverClose({}) { Text("Done") } }

// Menu (grow) with every item kind
LgMenu(label = { Text("Edit") }, side = LgSide.Bottom, align = LgAlign.Start) {
    LgMenuLabel("Text")
    LgMenuItem(onSelect = {}) { Text("Copy"); LgMenuShortcut("⌘C") }
    LgMenuCheckboxItem(checked, { checked = it }) { Text("Wrap") }
    LgMenuRadioGroup(value, { value = it }) { LgMenuRadioItem("a") { Text("A") } }
    LgMenuSeparator()
    LgMenuSub { LgMenuSubTrigger("More"); LgMenuSubContent { LgMenuItem("Archive", {}) } }
}

// Dropdown (stretch: the list swells out of the control on a neck; from = Top/Bottom; over = Center/Edge)
LgDropdownMenu(label = { Text("Sort") }) { LgDropdownMenuItem({}) { Text("Name") } }

// Select (stretch + matchWidth)
LgSelect("Fruit", listOf(LgSelectOption("a", "Apple")), value = v, onValueChange = { v = it })

// Dialog: state, controller, or confirm-from-code
LgDialog(open, { o, value -> open = o }, alert = true) { LgDialogTitle("Delete?"); LgDialogFooter { LgDialogClose("Cancel"); LgDialogClose("Delete", value = "confirm", variant = LgDialogVariant.Destructive) } }
val ctl = rememberLgDialogController(); LgDialogTrigger(ctl) { Text("Open") }; LgDialog(ctl) { ... }
val ask = remember { lgConfirm() }; LgDialog(ask.controller, alert = true) { ... }; if (ask()) remove()

// Toast
LgToaster(side = LgSide.Top, align = LgAlign.End, maxVisible = 3, gather = true)   // once, inside the root
LgToast("Event created"); LgToast.success(...); .info .warning .error .loading(...)
LgToast.update(id, title = "Done", type = LgToastType.Success); LgToast.dismiss(id); LgToast.dismiss()
LgToast.promise(loading = "Saving", success = { "Saved" }, error = { "Failed" }) { save() }
val second = createLgToaster(); LgToaster(toaster = second, side = LgSide.Bottom)
```

Low level: `LgPopup(open, onOpenChange, label, opening = Stretch|Morph|Grow, from, matchWidth, spec, side, align, sideOffset, alignOffset, over)`
is the shared body every component above wraps. `LgOverlay(visible, onBack) { ... }` publishes any composable into the root's overlay host.

## Mapping (source → Kotlin)

| Source | Kotlin | Notes |
|---|---|---|
| glass-popup.tsx: portal/top layer | `LgPopup.kt` `LgOverlayHost`, `LgOverlayController`, `LgOverlay` | One host per `LiquidGlassRoot`; entries in z-order (last shown on top); one `BackHandler` closes the top entry. |
| glass-popup.tsx: openings (`stretch`/`morph`/`grow`), `from`, open/ending lifecycle, the control becoming the surface | `LgPopupMotion.kt` (`LgPopupMotion`) | Same springs/timings as engine.ts tunes `GOOEY`, `MORPH`, `MENU` (`LgGooey`, `LgMorphTune`, `LgMenuTune` in `LgPopup.kt`). The press glow carries over (`LgGlass.glowNow`). |
| glass-popup.tsx: two canvases (control + surface), `lensFor`/`single`/`alone` | `LgPopupGlass.kt` | Drawn as one shape in the overlay; sharp + blurred capture side by side in one layer (`uFrostDx`). |
| glass-popup.tsx: layout, placement (side/align/offsets, edge flip/clamp), items fade-in, pick | `LgPopupUi.kt` (`LgPopup`, `LgPopupSpec`, `lgPopupItem`, `lgPopupPick`, `LgPopupText`) | Anchors from `onGloballyPositioned`, converted to host coordinates. |
| glass-popover.tsx | `LgPopover.kt` | Morph opening; Title/Description/Close parts; `over` Center/Edge. |
| glass-menu.tsx | `LgMenu.kt` | Grow opening; item, checkbox, radio group/item, group, label, shortcut, separator, sub/trigger/content; side/align. |
| glass-dropdown-menu.tsx | `LgDropdownMenu.kt` | Stretch opening, from Top/Bottom. |
| glass-select.tsx | `LgSelect.kt` | Stretch + matchWidth, check on the chosen option, placeholder, disabled options. |
| glass-dialog.tsx | `LgDialog.kt` | Surface glass (`lgSurfaceGlass`, `LgShadow`), rise/sink, dim, alert, modal, inline, controller, `lgConfirm`, footer ordering (written Cancel first, main last; 3, or 2 that do not fit, stack main-on-top; `stack` forces), IME lift. |
| glass-toast.tsx + UI SDK queue | `LgToast.kt` | `LgToastQueue` (timers, pause on press, update, promise, dismiss, cross-queue clearing), stack/list layout, swipe, header haze (`LgHaze`). |
| gallery | `LgGalleryPopups.kt` `LgGalleryPopupsSection()` | One call line in `LiquidGlassGallery.kt`. |

## Phase-1 hooks (small, additive)

- `LgRoot.kt`: `LiquidGlassRoot` provides `LocalLgOverlay` and composes `LgOverlayHost(overlay)` after its content.
- `LgGlass.kt`: `val glowNow` (read-only view of the press flash).
- `LgLens.kt`: `frostDx` field (reset to 0) + `uFrostDx` uniform.
- `LgShaders.kt`: `uniform float uFrostDx;` and `frostRead` reads at `+uFrostDx` px. 0 = previous behaviour exactly. Same shader, still
  compiled through `LgShaderRepo` and checked by `LgSelfCheck`; no new AGSL program.
- `LiquidGlassGallery.kt`: one line `LgGalleryPopupsSection()`.

## Deviations from the source, and why

1. **In-window overlays, not top-layer windows.** The kit uses the browser top layer / portals; here everything composes in the root's
   `LgOverlayHost` so the glass samples the real content behind it. Android `Popup`/`Dialog` windows would sample nothing.
2. **Escape → Back.** UI SDK's Escape handling is `BackHandler` on the topmost overlay entry. Outside press closes popups/menus and
   non-alert dialogs, same as the kit.
3. **No keyboard navigation in menus** (arrow keys, typeahead, roving focus). Touch tablet; hardware keyboard not a target.
4. **No `asChild` trigger on a button-group item** (group glass growing into the menu). Needs the group port; not in this branch.
5. **Two popup canvases drawn as one.** The kit stacks two WebGL canvases (control + surface) and the browser composites them;
   here one shape in one draw, with sharp | blurred captures in one layer, so one glass reads both (`uFrostDx`).
6. **Frost by pre-blurred layer.** As in phase 1: the source gathers 32 mip taps; here a `BlurEffect` layer, read once.
7. **Toast gather.** glass-gather.ts (page leaning towards the toast) belongs to the gather port; `LgToaster(onArrive = ...)` is the hook.
8. **Toast header reveal** (glass-layer.tsx `GlassReveal`) is reduced to an `AnimatedContent` fade + size tween (300 ms), the part the header uses.
9. **Units.** CSS px = dp throughout; rem = 16 dp.
