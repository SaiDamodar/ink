# Liquid Glass port, phase 2A: Switch, Checkbox, RangeSlider, GlassInput, GlassSearch

Branch `lg-ctl`. Builds on the phase-1 engine (`docs/LIQUID_GLASS_PORT.md`). Source: `controls/{Switch,Checkbox,RangeSlider,shared,Icon}.tsx`,
`controls/glass/{runtime,draw,useGlassCanvas,physics,tokens,refractionMap}.ts`, `glass-input.tsx`, `glass-search.tsx`, and the llms-full.txt pages.
Nothing here was run on a device (no adb): AGSL still compiles at runtime, see `LgSelfCheck`. No new AGSL was added (the controls use
`LgShaders.CONTROL`, the field glass uses the phase-1 glass program, now in its `+blob` variant while a droplet is out).

## Files

| File | Holds |
| --- | --- |
| `LgControlKit.kt` | controls/shared.ts, glass/useGlassCanvas.ts, glass/runtime.ts view/pointer-light/loop, glass/draw.ts `drawTrack`/`roundRect`/`scaleOptics` (as copy) |
| `LgCtlGlyph.kt` | controls/Icon.tsx (13 icons, the source's path data) |
| `LgSwitch.kt` / `LgCheckbox.kt` / `LgRangeSlider.kt` | the three controls (`GlassSwitch`, `GlassCheckbox` + `rememberLgGlassCap` = `useGlassCap`, `GlassRangeSlider`) |
| `LgDroplets.kt` | glass-layer.tsx droplet / bud machinery (`drop`, `budSprings`, `closing`, `budPull`, bridge, `ride`) as `LgDropletDriver` |
| `LgInput.kt` | `GlassInput`, `GlassInputError`, `LgInputController`, `LgFieldGlass` (the shared `OPTICS`), `INPUT_SHAKE`, `INPUT_ERROR` |
| `LgSearch.kt` | `GlassSearch`, `LgSearchLayer`, `LgSearchItem`, `LgAbortSignal`, `LgSearch` (= `SEARCH` / `SEARCH_QUICK`) |
| `LgGalleryControls.kt` | `LgGalleryControlsSection()`, one line in `LiquidGlassGallery.kt` |

Phase-1 files touched (additive, one line each): `LgModifier.kt` `drawGlass` picks `LgShaders.Variant(blob = lens has droplets/blob, near = ...)`
(before, only `+near` was ever chosen, so `LgLens.drops`/`dropOn` could not draw); `LiquidGlassGallery.kt` calls `LgGalleryControlsSection()`.
The droplet driver plugs into the existing `LgGlass.lensOverride` (it lifts the hook, runs the standard `fillLens`, then adds droplets) and
`LgGlass.extraStep`: `LgGlass.kt` is unchanged.

## Mapping

### controls/glass/runtime.ts + useGlassCanvas.ts -> `LgControlKit.kt`

| Source | Kotlin |
| --- | --- |
| `getGlassRuntime`/`createView`, `GlassViewSpec` | `rememberLgCtlView(step)` + `Modifier.lgCtlCanvas(view, canvasW/H, marginX/Top, unit, theme, drawBack, lens)`; `step(dt, reduced)` = the lambda; `draw(bg, fg, tokens)` = `drawBack` (dp, scope scaled to density) + `lens(LensState)` |
| the `bg` 2D canvas uploaded as `uBack` | a `GraphicsLayer` of the canvas size, `RenderEffect.createRuntimeShaderEffect(LgShaders.CONTROL, "uBack")` (same as the glass layers of phase 1; no bitmap, no upload) |
| `fg` canvas / `uFront` | none of the three controls paints one (labels are DOM): a 1x1 transparent `uFront`; `fgUnderLens` n/a |
| `render()` uniform block | `LgControlUniforms.apply` (phase 1) |
| `--glass-surface` | `LgRoot.surface` when there is a root, else `tokens.surface` |
| `themeOf` (data-theme / class dark) | `theme: LgCtlTheme?`; null = the root's surface luminance, else the system theme |
| `tick` loop, `wake`, `invalidate`, `IntersectionObserver` | `LgCtlView.drive()`: one `withFrameNanos` loop per control, asleep on a channel while nothing moves; `SideEffect { wake() }` = "any render repaints once"; reduced motion = `LgRoot.still` / `ANIMATOR_DURATION_SCALE == 0` (springs sit on targets) |
| pointer light (`beam`, `pointerLight`, `LIGHT`) | `LgCtlView.pointerDown/pointerUp/key`, `stepLight`, `fillLight`: a press that lands on the lens lights it where it landed (rise `2pi/0.24`, bounce 0.2, fade 0.42, strength .16 dark / .3 light); Space/Enter lights the centre |
| cursor light (`aimLight`, half-degree steps) | `LgCtlView.aim()` from `LgPointer` (root-relative dp, as `LgGlass`) |
| `focusRing` | `Modifier.lgCtlFocusRing` (2 dp #3291FF, 2 dp off the host) while focused |
| `useSyncedState` | `rememberLgCtlSynced(value, onChange)` (without `onChange` the control keeps its own state) |
| physics.ts, tokens.ts, refractionMap.ts, `scaleOptics` | phase 1 (`LgControlPhysics`, `LgTokens`, `LgRefractionMap`); `lgCtlOptics` = the object spread `{...scaleOptics(o,k), refraction, cornerRadius}` |

### Controls

| Source | Kotlin | Notes |
| --- | --- | --- |
| `Switch` | `GlassSwitch(checked, onChange, label, description, theme, color, size = Sm 22/Md 28/Lg 36, labelSide, enabled, lensScale 1.55, refraction 26, knobBounce 0.3)` | design units TRACK 137x60, KNOB 81x51, MARGIN 60/50/130; `pos` spring omega 15 zeta `1-knobBounce` (40 / 1 while dragging), `press` 16/0.6, knob swells while `pressed || travelling` (|pos - target| > 0.08); drag threshold 3 dp, flick 0.11 dp/ms over the last 80 ms; the pointer toggles on release, keys/label click flip at once; frost white `#fff`/`#e9ebef` |
| `Checkbox` + `useGlassCap` | `GlassCheckbox(checked = true, label, description, theme, color, shape, size 18/22/28, enabled, swell 1.18)`; `rememberLgGlassCap` (reusable by a Radio) | BOX 100, MARGIN 40/40/120, CAP 1.2, REST_BEND 0.55; fill spring 18/1; recessed `well` box, accent fill at alpha `p`, the check stroke dashed-in (`PathEffect.dashPathEffect`, offset `L(1-p)`, drawn once `p > 0.02`), lens `radius = r * hy / 50`; `pressed` = any pointer down, ends at pointer leave |
| `RangeSlider` | `GlassRangeSlider(value, onChange, min, max, step, label, theme, color, size Sm 8/Md 12/Lg 18/Xl 26, startIcon, endIcon, showValue, restFrost, refraction, dispersion, rimIntensity, magnification, motionStretch 3, motionSmoothing 30, pressSpeed 16, pressBounce 0.4)` | TRACK 32, LENS 245x120, REST 132x68, PRESS_LEAD 22, MARGIN 80/80/220; `glassCenter()` ported; value spring (omega = motionSmoothing, zeta 1), stretch = clamp(v * length * 3e-5 * motionStretch, +-0.04) low-passed at 18/s, `stretchX = 1+|s|`, `stretchY = 1 - 0.45|s|`, `shiftX = -60 s`; press on the track jumps there then drags relative to it; `JS Math.round` rounding of `value/step`; keyboard arrows (step), Page Up/Down (range/10), Home, End; `progressBarRangeInfo` + `setProgress` for TalkBack |
| `Icon` | `LgCtlGlyph(name, size = 15.dp, strokeWidth = 2f, color)` | `PathParser` over the source's path strings |

### glass-input.tsx -> `LgInput.kt`

| Source | Kotlin |
| --- | --- |
| `GlassInput` props (`size` 32/40/48, `pad` 12/16/18, `start`, `end`, `clearable`, `clearLabel`, `shake`, `material`, `tint .74`, `blur 3.5`, `optics`) | same names; text 13/14/16 sp; `value`/`onValueChange` (controlled) or `defaultValue` overload; `placeholder`, `label` (accessible name), `enabled`, `readOnly`, `invalid`, `controller`, `keyboardOptions/Actions`, `visualTransformation`, `width` (default 288 dp = w-72) |
| `OPTICS` (shared with Search) | `LgFieldGlass.OPTICS`, `merge()` = `{...OPTICS, ...optics, dark: {...}}` |
| `GlassLayer droplet = apart/merged/none` | `LgDropletDriver(count = 1, apart = out)`; `out = clearable && value != "" && enabled && !readOnly`; body pulls back `1.25 h * t`, bridge `0.34 h`, `closing` |
| text room closes by `h*APART - pad/2` over 300 ms `cubic-bezier(.2,.8,.2,1)` | `animateDpAsState` on the row's end padding |
| the cross (opacity .7, scale .4 -> 1, blur 6 -> 0, delay 150 + 300 ms in, 150 ms out) | one progress `p` with the same easing, on a `graphicsLayer` (blur through `BlurEffect`) |
| `INPUT_SHAKE` x = [0,-2,2,-2,2,0], 200 ms, easeIn per step | `LgInputShake`: five 40 ms `tween`s with `cubic-bezier(.42,0,1,1)` on `Modifier.offset` (a layout change, so the glass re-measures); two asks within 60 ms are one |
| `GlassInputError` (`match`, `hideAfter` 2000, `onShownChange`) | `GlassInputError(message, show, trigger, hideAfter, onShownChange)`; `INPUT_ERROR`: in = spring (bounce 0.2, visualDuration 0.2 -> stiffness (2pi/0.24)^2, damping ratio 0.8) from y 20 / scale 0.9 / blur 4; out = 300 ms `cubic-bezier(0,0,.58,1)` to y -20 / scale 1.4 / blur 12 from wherever it is; takes no room (`h-0`); `#CE2C3C1F` / `#FF5C6C29`, text `#A12D39` / `#FFA3AC`, px 14 py 6 14 sp tracking .02em; the message stays as a live region |

### glass-search.tsx -> `LgSearch.kt`

| Source | Kotlin |
| --- | --- |
| `layers {value,label,icon,items?,search?}`, items `{value,label,description,icon,keywords,disabled}` | `LgSearchLayer`, `LgSearchItem` (`search` = `suspend (query, LgAbortSignal) -> List<LgSearchItem>`, aborted when the text changes: the signal and the coroutine both) |
| `fold`, `rank` (5 start of label, 4 start of a word, 3 anywhere, 2 keyword; `max(1, rank)` for remote), stable sort, `limit`, `answered` | same, `Normalizer` NFKD + `[̀-ͯ]` + dotless i |
| `remote`, `waiting`, async join | `LaunchedEffect(query, layer, active)`; a generation counter stands in for `live` |
| `open = active && (rows.length > 0 || !loading)`, `leaving`, `last`, the "picture of the rows" while it shuts | same (`track`/`leaving`/`last`, static copy of the rows) |
| height spring (`SEARCH.opening` mass 7 / k 586 / c 132; `closing` 4 / 307 / 132; quick 1/545/47, 1/841/58), `land()`, "already open: new height at once", 0.85 h floor, `clip` one frame behind | `LaunchedEffect(goal, open, quick)` stepping `lgStepSpring(omega = sqrt(k/m), zeta = c / 2 sqrt(km))` on `withFrameNanos` (dt <= 1/30) |
| `fit = min(4, floor((width - 120) / 56))`, `droplets`, `waitable`, `rested` after `layersAfter`, `apart`, `melting` 91 ms | same |
| droplet row (`budSprings`, `BUD`, `budPull`, `ride`) | `LgDropletDriver` (row), droplet buttons ride on `LgRide` (`dx`, `size`, `out`) through `graphicsLayer`; icons fade in at 0.7 -> 0.99, scale from 0.4, blur 7 |
| row end padding `apart ? room + 8 : 14`, 500 / 248 ms (quick 250 / 200) | `animateDpAsState` |
| placeholder marquee (44 dp/s, gap 40, 14 dp edge fades) | `Marquee` (measured with `TextMeasurer`), only when the text does not fit |
| completion (`top.label` tail, "— Layer"), Tab / right arrow at end, Backspace in empty field, Escape | same, on `onPreviewKeyEvent`; arrows move the highlight; IME action Search runs the highlighted result |
| `arrive` (149 ms `cubic-bezier(.2,.9,.3,1.12)`, 1.1x, blur 4; reduced = 150 ms fade) | `Animatable` on a `graphicsLayer` |
| Command a11y (combobox/listbox, announcements) | `Role.DropdownList` + expanded state on the field, rows are buttons with `selected`, droplets and chips are buttons named by the layer, a polite live region with the result count 450 ms after typing pauses |
| the field is a surface (no pull), `restHeight 48`, rounded 24 | `liquidGlass(swell = false, pull = false, restHeight = 48.dp, shape = RoundedCornerShape(24.dp))` |

## Deviations (and why)

1. **Search grows in flow** (its layout height is the animated height) by default. The kit's host is `absolute`, the list overlays what is below.
   Compose only hit-tests a child inside its parent's bounds, so an overlaying list could not be touched; `overlay = true` reports 48 dp
   (source behaviour) for a parent that is tall enough.
2. **No form integration**: `name` (the hidden input), native validity flags, `required`/`pattern`, UI SDK Field/FieldLabel. `GlassInput` takes
   `invalid` and `LgInputController.shake()`; `GlassInputError` takes `show` / `trigger`. Inside a Field the kit shakes the whole Field (label and
   message too); here the glass shakes.
3. **`aria` -> Compose semantics**; "focus-visible" ring shows on any focus (touch does not focus these).
4. **Controls need no capture**: they paint their own track (as in the kit). The page colour under the lens is `LgRoot.surface` (the kit's
   `--glass-surface`), so on Ink's black page the lens reads black, not `#17181c`.
5. **Cursor light of the controls** is aimed at each draw, not on every mouse move (no redraw hook for a bare hover; touch is the main input).
6. **`backdrop-blur-[3px]` of the error pill** is not drawn (no capture under a plain pill); fill and text colours are the source's.
7. **Droplet nod**: not applicable (both hosts are `swell = false`: `nodRef` returns at once in the source).
8. `sm:text-[13px]` / phone `16px` text sizes: the tablet (`sm:`) sizes (13/14/16 sp) are used.
9. Source rounding `Math.round(raw / step) * step` (relative to 0, not `min`) and JS half-up rounding are kept.

## Check on a device first

`grep lg- ~/.cache/ink/diag.jsonl` (the `+blob` variants are in `LgSelfCheck`), then the gallery (Settings > About > long-press the version row):
the new section is under the controls demo. Things to look at: Switch drag + flick; Checkbox cap at rest (it must read as glass); RangeSlider
thumb white at rest / clear while held; Input droplet pinching off at the end while typing; Search budding after 2 s, melting back, the field
growing into results with Files joining 0.5 s later.
