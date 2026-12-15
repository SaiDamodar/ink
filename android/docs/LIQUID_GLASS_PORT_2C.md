# Liquid Glass port, phase 2C: motion components

Branch `lg-mot`, on top of phase 1 (`docs/LIQUID_GLASS_PORT.md`). Source: the kit's `src/components/liquid-glass/` (MIT,
(c) 2026 Bilal Abdullah Gürşen); the sweep/gather numbers are glimm's (MIT, Noman Ijaz) and the wave is Distortion Waves
0.1.0 (MIT, Jakub Antalik), both as the kit ships them. Constants, springs, easings and shader math are the source's; what
differs is listed under "Deviations". **Nothing was run on a device** (no adb / emulator): it compiles
(`compileReleaseKotlin` rc=0) and the new AGSL goes through `LgShaderRepo` + `LgSelfCheck` (`LgMotionShaders.all()`).

Demo: `LgGalleryMotionSection()` (`LgGalleryMotion.kt`), called once at the end of `LiquidGlassGallery`.

## Mapping

| Kit file | Kotlin | Public API |
| --- | --- | --- |
| `glass-tabs.tsx` | `LgTabs.kt` | `GlassTabs(options: List<LgTabOption<T>>, value, onValueChange, size = LgTabsSize.Md, dark = true, highlightColor, enabled)` |
| `glass-lens.tsx` | `LgLensTravel.kt` | `GlassLens(selected, onSelect, lensColor, selectedColor, trackColor, shape) { Modifier.lensOption(key) }`; `LgLensController` (press, drag, travel, grace) |
| `glass-accordion.tsx` | `LgAccordion.kt` | `GlassAccordion(items: List<LgAccordionItem>, state = rememberLgAccordionState(initial, multiple, collapsible), variant = Pills/Tiles, bounce, tempo, tint, blur, optics)`; `GlassAccordionPrevious/Next/Close(state)` |
| `glass-slide-to-confirm.tsx` | `LgSlideToConfirm.kt` | `GlassSlideToConfirm(label, onConfirm: suspend, pendingLabel, successLabel, errorLabel, threshold, resetAfter, hint, shimmer, icon, size, fillColor, fillInk, fill, mirror, enabled, dark, pageTurn: LgSweepSpec?)` |
| `glass-action-button.tsx` | `LgActionButton.kt` | `GlassActionButton(label, onAction: suspend, pendingLabel, successLabel, errorLabel, resetAfter, resetKey, icon, sweep: LgSweepSpec?, material, size, tint, fill)`; icons `LgIconArrow/Spinner/Check` |
| `glass-sweep.ts` | `LgSweep.kt` | `root.sweep.sweepPage(lgSweepFrom(rectPx, from, density, root), work: Deferred, change)`, `root.sweep.pull(target, along, down)` (= `pullPage`), `LgSweepConfig`, `LgSweepTune` |
| `glass-gather.ts` | `LgGather.kt` (+ `LgSweep.gather`) | `root.sweep.gather(atDp, span, keep, keepRadius, haze)`, `LgGatherConfig`, AGSL `LgGather.SRC` |
| `glass-wave-model.ts` | `LgWave.kt` | `lgWaveFront`, `lgRimLumps`, particles, palettes, `LgWaveStyle` |
| `glass-wave-renderer.ts` | `LgWave.kt` | AGSL `LgWave.SRC` (MAIN_FRAG) |
| `glass-layer.tsx` leftovers | `LgLayerExtras.kt` | `Modifier.liquidGlass(droplet = LgDropletMode.Apart/Merged)` (droplets / bud row), `GlassReveal`, `rememberLgReveal`, `GlassButtonGroupRevealItem` (group reveal), `LgInnermost` |

## Hooks added to phase-1 files (all additive)

* `LgGlass.kt`: `droplet`, `root`, `lit()`, `nod()`; droplet geometry in `fillLens`/`step`; a press belongs to the innermost glass
  under it (`LgInnermost.under`): the outer glass gets no light, flash or pull.
* `LgModifier.kt`: `liquidGlass(droplet, over, interactive)`; picks the `+blob` variants when droplets are on;
  `resolveCorners` is `internal` (the accordion tiles refresh their outline when only the corners spring).
* `LgRoot.kt`: `LgRoot.sweep` (`LgSweep`), the page layer it records while a turn plays, `lgSweepLayer` overlay.
* `LgComponents.kt`: `GroupCtx` / `LocalGroup` internal (group reveal item).
* `LgSelfCheck.kt`: compiles + runs every `LgMotionShaders.all()` program (gather, wave).
* `LiquidGlassGallery.kt`: one line, `LgGalleryMotionSection()`.

## Accordion notes

* Pills: width and height tween together on cubic-bezier(0.645, 0.045, 0.355, 1), 450/450 ms (quick 300/250); a reversal takes
  as much less time as the way it had come (`head`); label out 150 ms / back 300 ms after 200 ms (quick 150 after 150), scale .9,
  origin start; content in 400 ms after 150 ms rising 16 dp, out 150 ms (quick 200 after 100 / 120). The card is
  min(400 dp, width − 80 dp). Escape closes.
* Tiles: one spring per height / margins / corners (k 300, c 20 or 35 flat; quick 545 / 35 or 47), 0.25 ms slices,
  rest |dx| < 0.05 and |v| < 0.5; closed neighbours overlap 1 dp; a negative height pulls the tile's end up. Answer clears
  from blur 2 dp over 300 ms (0.22, 1, 0.36, 1). Chevron turns in 200 ms.
* Motion runs on the Compose frame clock before layout, so the glass is drawn at the host's size of that frame (the kit's
  `engine.drive`).

## Deviations (and why)

1. **Accordion API**: an item list + `LgAccordionState` instead of nested `Item/Trigger/Content` children (Compose has no
   DOM to query; the state is UI SDK's controller). Focus following the card, `hiddenUntilFound` / find-in-page and `h3`
   headings are reduced to Compose semantics (heading, expanded/collapsed). Hover underline on tiles: no hover on a tablet.
2. **Accordion buttons**: a 36 dp clear glass disc built directly on `liquidGlass` instead of `GlassButton` (its fixed
   horizontal padding would leave no room for the icon in 36 dp); same glass, `pull = false`, 0.4 alpha when disabled.
3. **SLACK / ROOM / `except`** (per-glass capture margins and exclusions): not needed. The port's capture is the root's single
   source layer drawn by reference, which already covers the whole window and never contains glass.
4. **Sweep**: the kit's no-WebGL2 band fallback is not ported; without AGSL (API < 33) or with reduced motion `sweepPage`
   returns false and the caller turns the page directly. The View Transition is an overlay at the root: the old page Bitmap
   clipped to what is ahead of the front, `change` committed behind it.
5. **Gather / wave shaders**: AGSL has no mip chain, so `textureLod` soft reads become box reads as wide as the mip texel, and
   the wave's blurred screens are pre-blurred Bitmaps passed as child shaders; `pow(x, 2)` → `x*x`.
6. **Slide to confirm**: track, fill and label drawn on one Canvas that is also the glass thumb's `underlay` (what it bends);
   keyboard: arrows / Enter via `onPreviewKeyEvent`.
7. **Tabs**: the UI SDK radiogroup behaviour (arrow keys, hidden form radio) is left to Compose semantics.
8. Shadow `0 1px 2px rgb(0 0 0 / .05)` under pills/tiles is drawn outside the shape only (an outer CSS box-shadow never paints
   inside); on Ink's black page it is invisible anyway.

## Risks

* Never run on hardware: AGSL compile errors would show in `LgShaderRepo.problems` / the gallery's self-check line.
* The sweep allocates page Bitmaps per turn (window size, plus half-size blurred copies): fine for one turn at a time, not for
  rapid repeats (`canSweep()` refuses while one plays).
