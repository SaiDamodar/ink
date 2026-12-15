# Liquid Glass port (phase 1: the engine)

Native Android port (Kotlin, Jetpack Compose, AGSL `RuntimeShader`) of the rendering **engine** of the Liquid Glass UI kit,
https://liquidglass.onemorethink.dev, source https://github.com/bilalgursen/liquid-glass (MIT, (c) 2026 Bilal Abdullah Gursen,
notice kept in `app/src/main/assets/licenses/liquid-glass-LICENSE.txt`). Branch `v2-lg` of Ink 2.0.3. Package `home.sai.ink.lg`
(`app/src/main/java/home/sai/ink/lg/`). The goal is the kit's look and motion, not an approximation: the shader math, every
constant and the physics are the source's. Existing `Glass.kt` usages are untouched (phase 2 swaps them).

Status: builds (`assembleRelease` rc=0). **Nothing was run on a device** (no adb, no emulator): AGSL compiles at runtime, see
"Self-check" and "Risks".

---------------------------------------------------------------------------------------------------------------------------

## 1. Engine API for phase 2 (read this first)

### One root, one capture

```kotlin
LiquidGlassRoot(Modifier.fillMaxSize(), surface = Color.Black) {      // provides LocalLgRoot + the cursor light
    LiquidGlassSource(Modifier.fillMaxSize()) { HomeGrid() }          // == Modifier.liquidGlassSource(): what the glass bends
    // glass elements AFTER the source in z-order (siblings drawn later), never inside it:
    GlassButton("Save", onClick = { }) 
    GlassCard(Modifier.size(220.dp, 150.dp)) { Text("...") }
}
```

* `liquidGlassSource` records its content once per frame into the root's `GraphicsLayer` (`LgRoot.layer`). That is the kit's
  single DOM snapshot. Scrolling/animating content re-records it; the glass layers draw that same `RenderNode` by reference,
  so they update without being re-recorded. **One source per root.** A second screen/window (Dialog, Popup) needs its own
  `LiquidGlassRoot`. The editor `AndroidView` is not captured (same limit as Kyant's backdrop today).
* Glass must not be a descendant of the source (it would sample itself). The kit's `skip: el === host` is therefore free.
* `surface` = the page colour the glass sits on (the kit's `surfaceColorOf`): tint colour choice, empty-capture colour, the
  light's strength and the halo use it. Ink: black.

### The primitive

```kotlin
Modifier.liquidGlass(
    shape = RoundedCornerShape(percent = 50),   // pill, or any RoundedCornerShape / per-corner radii; Rectangle -> 0
    material = LgMaterial.Clear | Tinted,       // GlassMaterial
    tint = 0.6f,                                // clear: tint cover 0..1 (GlassLayer.tint)
    blur = 0.dp,                                // clear: frost (GlassLayer.blur, like CSS blur()); shader reads the blurred capture
    backdropBlur = 0.dp,                        // blur the capture but keep the sharp-bend optics (badge)
    optics = LgOptics(...),                     // GlassOptics: tintColor, border*, outline*, frostMix, saturation, bendMode, bendDepth,
                                                //   bendCurve, dispersion, magnify, zoom, rimShine, light, rim, rimWidth, bevel,
                                                //   fresnel, inner, reflection, caustic, mirror, cursorLight, shadow*, dark = LgDark(..)
    fill = Color,                               // tinted: the colour (the host's bg-* in the kit)
    live = false, swell = true, pull = true,    // swell: hover/press growth (button); pull: PULL gel drag
    restHeight = null, pulse = null, pulseHold = null, enabled = true,
    fallback = LgFallback.clearButton(dark) | card(tint, dark) | tinted(fill),   // the CSS look
    underlay = { g: LgGlass -> ... },           // drawn into the glass's picture over the capture (badge text)
    state = remember { LgGlass() },             // read darkGlass/isDark()/toneColor(), call pulse()/light(), set hooks
)
```

`LgGlass` is the GlassLayer state (springs press 16/0.6, hover 17/0.42 + 12/0.34, scale, pulse, LIGHT, GLOW, PULL).
`g.light(brief)` = `engine.light(view)`; `g.pulse()` = the `pulse` prop; `g.lensOverride` lets a component fill its own `LgLens`
(GlassBadge does; call `g.finishLens(m, h)` at its end); `g.extraStep` adds motion to the frame loop.

### Components built on it (ported): `GlassButton`, `GlassButtonGroup` (+`Item`/`Separator`/`Text`), `GlassCard`, `GlassBadge`,
`GlassSwapText` / `GlassSwap` (the label swap). New components follow the same recipe: pick sizes/fill/optics like the TSX,
call `liquidGlass(...)`, put content inside; never draw a light of your own (AGENTS.md rule, engine does GLOW + LIGHT).

### Lower level (for popups, tabs lens, sweep, controls)

| Need | Use |
| --- | --- |
| a lens with droplets / a blob / melting | `LgLens` (droplet, `drops[]`, blob*), shader variant `LgShaders.BLOB`/`ALL`; `LgGlass.lensOverride` to feed your own geometry |
| the shader directly | `LgShaderRepo.get(LgShaders.Variant)` -> shared `RuntimeShader`; `LgUniforms.apply(shader, variant, lens, frame, LgShaderRepo.guard)`; `RenderEffect.createRuntimeShaderEffect(shader, "uBack")` on a layer whose content is the capture (see `drawGlass` in `LgModifier.kt`) |
| springs | `LgSpring`, `lgStepSpring(s, target, omega, zeta, dt)`, `LgSprings.*`, `lgRubberBand` |
| light of a press on a surface | `LgGlass.light(brief)` (GLOW), pointer light is automatic (LIGHT) |
| the controls' shader (Switch/Checkbox/RangeSlider) | `LgShaders.CONTROL`, `LgShaderRepo.programControl()`, `LgControlUniforms.apply(...)`, `LgControlPhysics.pressedLens`, `LgTokens`; demo in the gallery |
| cohesion (buttons melt) | automatic between `swell=true` glasses of one root (`LgCohere`); switch off with `LgCohesion.on = false` |
| reduced motion | `Settings.Global.ANIMATOR_DURATION_SCALE == 0` -> `LgRoot.still` -> springs sit on targets |
| debug | `LgShaderRepo.problems`, `LgSelfCheck.report`, `LgShaderRepo.forceFallback` |

Threading: everything runs on the main thread; one shared `RuntimeShader` per variant is mutated and snapshotted into a
`RenderEffect` right away (RuntimeShader builds an immutable native instance on `getNativeInstance`), so one compile serves
every glass.

---------------------------------------------------------------------------------------------------------------------------

## 2. How the pipeline maps

| Kit | Port |
| --- | --- |
| per glass: 2D canvas (body + padding for shadow) painted with a DOM picture of the page behind it (`dom-snapshot.ts` `drawDom`), uploaded as `uBack` texture with mipmaps; WebGL2 draws into one shared GL canvas, result copied into the glass's own canvas | one `GraphicsLayer` per glass ("glass layer", sized canvas + mirror reach) records the **root capture** translated to its place; `renderEffect = RenderEffect.createRuntimeShaderEffect(ported AGSL, "uBack")` runs the shader on it; the layer is drawn at the canvas position. No copy, no upload, no per-glass page walk |
| `drawAround()` picture (what surrounds the glass, for the rim mirror) | same capture, read outside the canvas (`uReach` of room in the glass layer); one tap per patch instead of mip-blurred taps |
| frost: 32 spiral taps of mip levels | the capture is blurred first in a nested `GraphicsLayer` (`BlurEffect(sigma = blur dp * density)`); the shader reads it once |
| `textureLod(uBack, st, lod)` | 4-tap gather as wide as that mip texel (`backdrop(st, lod)`) |
| front layer `uFront` (selected labels) | not needed: Compose draws labels over the glass |
| dirty/repaint scheduling (`wake`, `REPAINT_EVERY`, `whenSettled`, `slack`, IntersectionObserver) | Compose invalidation: `LgGlass.tick` is read in the draw block; the root's frame loop (`LgRoot.drive`, `withFrameNanos`) runs only while a spring moves and stops at rest |
| scroll / content change | the source re-records, HWUI re-runs the glass layers' RenderEffect; a glass that itself moves re-records through `onGloballyPositioned` |

Per-frame allocation: lens, frame, uniform scratch arrays, springs are preallocated. Unavoidable per *animating* glass frame:
one `RenderEffect` (+ its Compose wrapper) because a RenderEffect snapshots the uniforms, and `withFrameNanos`' closure. Static glass
allocates nothing.

---------------------------------------------------------------------------------------------------------------------------

## 3. File map: source -> Kotlin

### engine.ts -> `LgEngine.kt`, `LgLens.kt`, `LgShaders.kt`, `LgGlass.kt`, `LgCohere.kt`, `LgRoot.kt`, `LgModifier.kt`

| engine.ts | Kotlin |
| --- | --- |
| `Spring`, `stepSpring` | `LgSpring`, `lgStepSpring` (LgEngine.kt) |
| `lerp`, `clamp`, `smooth`, `rubberBand`, `DESIGN_HEIGHT` | `lgLerp`, `lgClamp`, `lgSmooth`, `lgRubberBand`, `LG_DESIGN_HEIGHT` |
| `SPRINGS` | `LgSprings` |
| `GLOW`, `GLOW_SMALL`, `GLOW_BRIEF`, `MORPH_GLOW(_SMALL)` | `LgGlow` (`GLOW`, `SMALL`, `BRIEF_*`, `MORPH`, `MORPH_SMALL`) |
| `MIRROR` | `LgMirror` |
| `LIGHT` | `LgLight` |
| `PULL` | `LgPull` |
| `COHESION`, `cohesionSoftness` | `LgCohesion` (`softness`) |
| `BUD` | `LgBud` (constants only; the bud driver is phase 2 with ActionButton/Search) |
| `QUICK`, `TEMPO_CSS`, `GlassTempo`, `setGlassTempo`, `tempoOf` | `LgQuick`, `LgTempo` (swap/letter times per tempo, used by GlassSwap). Page-wide tempo registry not ported |
| `GOOEY`, `MENU`, `HANDED_ON` | not ported (popup/menu = phase 2) |
| `GlassLens` (type) | `LgLens` (mutable, reused); fields 1:1 (droplet, droplets, blob, bevel, band, shadow*, strength, color, surface, edgeClear, border*, outline, refraction{refract,magnify,dispersion,blurCenter,blurEdge,frost,blur,blurMix,radial,bezel{depth,bend,zoom,split,shine}}, reflection, tune*, glow, light, aim/mix) |
| `GlassView`, `GlassEngine` (add/remove/wake/drive/light/lit/resolveColor) | `LgGlass` + `LgRoot` (`wake`, `drive`, `buttons`), `LgGlass.light()`; `drive(step)` = the root loop (a motion that must run on the glass's frame sets `g.extraStep`); `resolveColor` = Compose `Color` |
| `VERTEX`, `FRAGMENT` | `LgShaders.GLASS` (+ `source(variant)`); vertex shader n/a (RenderEffect) |
| `draw()` uniform block (`set('uSize', ...)` ... `set('uNear*')`) | `LgUniforms.apply` |
| `aimOf`, `shineOf`, `flashOf`, `flashTune`, `flash`, `stepFlash`, `stepLight`, pointer `beam`/`lights`/`under`/`innermost` | `LgGlass.fillLens`/`finishLens`, `lightInto`, `glowInto`, `flashTune`, `flash`, `stepFlash`, `step`, `pointerDown/Move/Up`. "innermost" (a press belongs to the innermost glass) is not needed: Compose delivers the press to every glass under it in the Initial pass, a card behind a button would also light: **TODO phase 2** if cards hold buttons (set `pointerLight=false` on the card meanwhile) |
| `stepPull`, `restOf`, `letGo` | `LgGlass.stepPull` (host `translate`/`scale` become `pullX/pullY` + `contentScaleX/Y` applied to the content in the draw block; the glass itself is drawn translated and stretched through the lens `hx*px, hy*py`) |
| `cohere`, `measure`, `nearValues`, `nears`, `NEAR*` | `LgCohere.update/measure/nearValues` |
| `createEngine`: textures, `layersFor`, `upload`, `BACK_SKIP`, `FROST_PASS`, `PART`, `SHOWN`, `AROUND_*`, `REPAINT_EVERY`, context loss | not ported: replaced by the capture (see section 2) |
| `pointer` (cursor light), `pointermove` | `LgPointer` + the root's hover `pointerInput` (mouse / stylus only) |
| `prefers-reduced-motion` | `lgReducedMotion(ctx)` -> `LgRoot.still` |

### glass-layer.tsx -> `LgGlass.kt`, `LgModifier.kt`, `LgComponents.kt`

| glass-layer.tsx | Kotlin |
| --- | --- |
| `GlassLayer` props (`material`, `tint`, `blur`, `live`, `swell`, `pulse`, `pulseHold`, `pull`, `restHeight`, `optics`) | `Modifier.liquidGlass(...)` params; `LgOptics` = `GlassOptics`, `LgDark` = `GlassOptics.dark` |
| `droplet`, `data-glass-drop`, `buds` (apart/merged, rows) | **not yet**: shader + `LgLens` + `LgBud` ready; the `drop`/`bud` springs and the DOM measuring of drop children arrive with GlassActionButton/Search (phase 2) |
| `backdrop` (selector), `except`, `trigger`, `slack`, `fixedWidth`, `whenSettled`, `SETTLE`, `GROW*` | n/a (one capture per root; layers are not canvases). `trigger`: wrap the clickable |
| view.step (press/growX/growY/scale springs, pulse `settle`, `bend`/`--glass-bend`, `colorT`) | `LgGlass.step` (bend -> `bendX/bendY`, applied to content scale) |
| lens(): paddings (`padX`, `above`, `padBottom`), `unit`, `bevel`, `radius`, `band`, `shadow*`, colours, tint choice (light page white / dark page black / `dark.tintColor`), tone, borders, outline, refraction constants (44->37, 0.12, 0.35, 2.2), `bezel` | `LgGlass.fillLens` (line for line) |
| `PRESS_SCALE 1.08`, `HOVER_SCALE 1.04`, `HOVER_GROW .08`, `MAX_GROW_PX 6`, `PULSE .16`, `PULSE_KICK`, `PULSE_BEND` | `LgLayerConst` |
| tinted: reads host fill/border from CSS | `fill` / `fillBorder` parameters |
| `data-glass-tone` | `LgGlass.isDark()` / `toneColor()` (text white on dark glass, neutral-900 on light) |
| `data-glass-ready`, fallback CSS | `LgGlass.ready` (first frame draws `LgFallback`), `LgFallback.clearButton/card/tinted` |
| `GlassSwap` (letters `glass-letter` .4s ease-out, delay c*.01s; icons `glass-in` .38s cubic-bezier(.2,.8,.2,1)) | `GlassSwapText`, `GlassSwap` (Quick tempo: .25s, cubic-bezier(.23,1,.32,1)) |
| `GlassReveal`, `followGlass`, `GLASS_REVEAL` | not ported (phase 2, Button Group `reveal` / toast header) |
| `lightGlass`, `GlassStyles`, `GLASS_CSS` | `LgGlass.light()`; CSS n/a |

### Components

| Source | Kotlin | Notes |
| --- | --- | --- |
| glass-button.tsx | `GlassButton` (two overloads), `LgButtonSize` Sm 32/Md 40/Lg 48/Xl 64 dp (gap 6/8/8/10, px 16/20/24/32, text 13/14/15/18, icon 14/16/18/20), `LgIconPosition` | text colour by tone (white on dark glass), disabled 40% opacity, `tint` default 0.6, `pull`, `pulse`, label swap |
| glass-button-group.tsx | `GlassButtonGroup(vertical, size, material = Tinted, nested)`, `GlassButtonGroupItem`, `GlassButtonGroupSeparator`, `GlassButtonGroupText`, `LgGroupSize` | one glass body (padding 2/4/4, item 28/32/40, vertical corners 16/20/24, STACKED optics 0.35/0.35, separators 14/16/20 dp at 20% current colour); nested groups = 8 dp row, each its own body (they melt via COHESION when closer than the bridge's reach). Not ported: Toolbar roving focus / arrow keys, `reveal` |
| glass-card.tsx | `GlassCard`, `LgCard` (`CARD_OPTICS`, `DARK`, `TINT .85`, `BLUR 3`) | radial bend 6.5% of the window, bendCurve 12, bendDepth .7, saturation 1.5, dark: #282828 at .62, white line 45% .95 dp, black outline 17% .1 dp; the two-layer CSS shadow (0 16.5px 36px, 0 26.4px 55.9px, 8% black) is drawn outside the shape with `BlurMaskFilter(blur/2)` |
| glass-badge.tsx | `GlassBadge` | 22x64 dp, own lens (unit = h/80, OPTICS .9, refract 22*OPTICS, magnify .1, dispersion .12, blurEdge 2.2), underlay = tint at `tint` .82 over the capture + flowing text strip (`HOVER_SPEED 3.5`, `HOVER_ACCEL 1.6`, dots 4x4, 12 sp semibold), `boosted` = parent hover, reduced motion: still centred text, CSS marquee fallback with 18% edge fades |

### controls/glass -> `LgShaders.CONTROL`, `LgControls.kt`, `LgEngine.kt`

| Source | Kotlin |
| --- | --- |
| runtime.ts `FRAGMENT` | `LgShaders.CONTROL` (statement for statement; `uFront`/`uBack` read with `eval`) |
| runtime.ts uniform block + `render()` | `LgControlUniforms.apply` |
| runtime.ts view loop, pointer light, texture upload | not ported (phase 2 `Switch`/`Checkbox`/`RangeSlider` use `LgGlass`-style state; the gallery has a thumb demo) |
| physics.ts `stepSpring`, `PRESS`, `HOVER_X/Y`, `sliderOptics`, `LensState`, `pressedLens`, `lerp`, `saturate` | `lgStepSpring`, `LgControlPhysics.*` |
| tokens.ts `glassTokens`, `hexToRgb` | `LgTokens`, `LgTokens.rgb` |
| refractionMap.ts `createRefractionMap` | `LgRefractionMap.create` (returns a `Bitmap` + `scale`) |
| draw.ts `scaleOptics`; `drawTrack` | `LgControlPhysics.scaleOptics`; track drawn in the gallery demo. `roundRect`/`drawLabel`/`drawIcon` = Compose/Canvas |
| useGlassCanvas.ts | n/a |

### Other

| Source | Kotlin |
| --- | --- |
| dom-snapshot.ts | `LgRoot` + `liquidGlassSource` (GraphicsLayer capture) |
| llms/AGENTS/README | read for intended behaviour (fallbacks, reduced motion, "clear glass over a flat colour -> use tinted") |
| glass-popup/menu/select/dialog/toast/tabs/lens/search/accordion/slide-to-confirm/action-button/sweep/gather/wave*/input/dropdown/popover | phase 2 |

---------------------------------------------------------------------------------------------------------------------------

## 4. Shaders and uniforms

Programs (`LgShaders.all()`): `glass` (lean: Button, Group, Card, Badge), `glass+near` (cohesion: chosen automatically by a
glass that has neighbours), `glass+blob` and `glass+blob+near` (droplets/blob/neck/own glass: phase 2), `control`. AGSL has no
preprocessor, so the variants are cut from one template (`//@B{ ... //@B}`, `//@!B{`, `//@N{`) by `LgShaders.source`.

### Every uniform: GLSL (engine.ts) -> AGSL (`LgUniforms.apply`)

All names are kept. Units: design units unless noted. `px/uUnit` = design units; `uUnit` = device px per design unit.

| Uniform | Set from | Notes |
| --- | --- | --- |
| `uSize` | canvas device px | as source (`devW`, `devH`) |
| `uOffset` (new) | canvas origin inside the glass layer, device px | the layer has `uReach` of room on every side; replaces GL `gl_FragCoord` origin |
| `uLayer` (new) | layer size, device px | clamp for the mirror reads |
| `uCenter`, `uHalf`, `uRadius`, `uCorners`, `uFieldRadius`(declared, unused as in source's main), `uFieldCorners`, `uBodyX`, `uBand` | lens | 1:1 |
| `uUnit`, `uDevicePx`, `uCssPx` | `unit*dpr`, `1/(unit*dpr)`, `1/unit` | dpr is the density (the kit clamps to 2; not clamped here) |
| `uBevel`, `uRim`, `uCaustic`, `uInner`, `uTopRefl`, `uTopBase`, `uRimWidth`, `uFresnel` | `max(bevel,2)`, `0.55/0.08/0.1/0.3/0.02 * strength * tune`, `0.02*fresnel` | 1:1 |
| `uShadow`, `uShadowSoft`, `uShadowOffset`, `uShadowFlush` | lens | 1:1 |
| `uLightMix`, `uLightDir`, `uLight`, `uGlow`, `uGlowHalo`, `uGlowBlob` | `aim`/`mix` (cursor), LIGHT, GLOW | 1:1 |
| `uEdgeClear`, `uSurface`, `uColor`, `uBorder`, `uBorderWidth`, `uBorderAlpha`, `uOutline`, `uOutlineWidth` | lens | 1:1 |
| `uTextured`, `uRefract`, `uMag`, `uDisp`, `uBlurCenter`, `uBlurEdge`, `uBlurShift`, `uFrost`, `uFrostBlur`, `uFrostMix`, `uFrostEdge`, `uSaturation`, `uBendCurve`, `uEdgeBand`, `uRadial`, `uBezel`, `uBezelShine` | lens / tune | 1:1 (`uRadial` uses the window dp size as the viewport) |
| `uMirror`, `uSeen`, `uBounce`, `uFall`, `uSoft`, `uUnder`, `uReach` | `MIRROR` | 1:1 |
| `uDrop`, `uDrops[4]`, `uDropCount`, `uBlob`, `uBlobShape`, `uBlobNeck`, `uBlobFade`, `uBlobMat`, `uBlobLine`, `uBlobLook` | lens | 1:1, only in `+blob` variants |
| `uNearCount`, `uNear[4]`, `uNearShape[4]`, `uNearTint[4]`, `uNearLine[4]`, `uNearLook[4]`, `uNearShade[4]`, `uNearMirror[4]`, `uNearGlow[4]`, `uNearLight[4]`, `uNearPair[4]`, `uNearFade` | `LgCohere` | 1:1, only in `+near` variants; the packed per-neighbour values are unpacked into per-name arrays |
| `uBack` | `uniform shader` = the glass layer content (capture + underlay) | texture -> child shader |
| `uFront`, `uAround`, `uAroundBox`, `uAroundScale`, `uFrostPic`, `uFrostPass`, `uBackSkip` | **dropped** | see below |

### Constants kept (all unchanged)

`DESIGN_HEIGHT 120`, bevel `lerp(120*.42, 62, press)`, refract `lerp(44, 37, press)`, dispersion .12, blurCenter .35, blurEdge 2.2,
normal strength 42 (+ `e = 1.25`), height exponent 1/1.4, `dim` gamma 1/2.2, inner shading bands (-.19/-.024, -.73/-.13, ring
.45/.26, weights 2.2/2.0/1.5), rim width 1.1 px (x1.6 line, x1.8 offset), fresnel power 6, studio terms (.9/.2/.55), cursor
lean .4, caustic colour (1, .92, .86) over (.72, .98), shadow (near -6.., far -10.., x1.5 / x1.6, clamp .85, fade 14), top
reflection (1,1,.72), `0.6`, mirror taps (.4/.3/.3 at .4+.3i), `uBlurShift = log2(unit*dpr/2.27)`, blob/neck/droplet melts, halo
28, bezel 7-tap read (.7778 frosted) and the iOS rim shine (1.22 px).

### GLSL -> AGSL changes

1. `texture`/`textureLod(uBack, uv, lod)` -> `uBack.eval(pixel)` in layer pixels (origin top-left); the `lod` argument becomes a
   4-tap gather of that mip texel's width (`backdrop()`), because AGSL has no mip chain; uv clamp 0.0005..0.9995 kept.
2. `gl_FragCoord` (origin bottom-left) -> `fragCoord` (top-left): the `uSize.y - fc.y` flip is gone.
3. `fwidth(dist)` is unavailable -> constant `1.25 * uDevicePx` (one device px times the mean gradient factor of an SDF).
4. `smoothstep(a, b, x)` with `a > b` (used 12 times) is undefined in GLSL ES -> own `sstep()` with the formula the GPUs use.
5. `dim(float)` / `dim(vec3)` overloads -> `dim1` / `dim3`; local `refract` -> `bendAmt` (shadowed a built-in).
6. `layout(std140) uniform Lens {}` (controls) -> plain uniforms; GL varyings `vUv * uSize` -> `fragCoord`.
7. Local array initialisers `float[4](...)` -> declared, then filled in a loop; `nearBox(int i, ...)` inlined (AGSL / SkSL ES2
   rules allow only loop-index or constant indexing); `uSeen[i]` (vector index) -> a ternary.
8. `if (...) break;` in `for (int i = 0; i < 4; i++)` kept (constant-bound loops with `break` are legal).
9. Output: `half4` premultiplied colour, as the source's premultiplied canvas.
10. The frost's own pass (`FROST_PASS`, `uFrostPic`, `pre` branch), `uBackSkip`, the `frostDeep` blend, `step(dt, 0.0)` tap masking in
    `frostedRadial`: replaced by the pre-blurred layer (one read). Effect: the card's rim keeps what the blur gathered outside the
    glass, where the kit masks those taps. `frostEdge` (frost thinning towards the rim) therefore has no effect; `frostMix < 1`
    mixes the sharp bend with the blurred read of the same pre-blurred layer (the kit mixes with the truly sharp one).
11. `uAround` (a separate blurred picture of the surroundings) -> the capture itself, one tap per patch. The three-tap patch
    (`across`) softens it; the kit's picture is blurred by mip levels, so a hard-edged neighbour reads slightly crisper on the rim.
12. `uFront` (labels over the glass) dropped: Compose draws labels above.

### Not ported, and why

* `FROST_PASS`, `BACK_SKIP`, `PART`, `SHOWN`, texture caching/`upload`, `AROUND_*`: optimisations of a WebGL canvas bridge that
  does not exist here.
* DOM-only logic: `IntersectionObserver`, `ResizeObserver`, `MutationObserver`, `getComputedStyle` colour probing, `drawDom`
  (dom-snapshot.ts, 846 lines), `data-glass-*` attributes, tempo CSS, `GlassStyles`.
* Droplet/bud/`nod` springs of `GlassLayer`, `GlassReveal`, `followGlass`: ActionButton/Search/Button Group `reveal` (phase 2).
* Toolbar behaviour (UI SDK roving focus) of the button group: Compose focus handles tab; arrows not wired.
* "Innermost glass under a press" arbitration and the keyboard (Space/Enter) light/flash: not yet (hardware keyboard on the Pad).
* Page tempo registry (`setGlassTempo`): per-component `tempo` only.
* `glass-popup`, menus, select, dialog, toast, tabs lens, search, accordion, slide-to-confirm, sweep, wave shaders: phase 2.

---------------------------------------------------------------------------------------------------------------------------

## 5. Fallbacks (as the kit)

* Before the first frame: every glass draws `LgFallback` first (`data-glass-ready` is set after the first frame), then the glass.
* No `RuntimeShader` (API < 33), no `LiquidGlassRoot`/source, or an AGSL program that failed to build: the fallback stays
  (`LgShaderRepo.get` returns null; the reason goes to DevLog `lg-shader-compile` and the gallery).
  Fallback styles are the kit's CSS classes: clear = `bg-white/60 border-black/10` (dark page `bg-white/10 border-white/15`), card =
  `bg-white/tint` (dark `bg-[#282828]/tint border-white/45`), tinted = the fill, badge = blue pill + marquee under a mask.
  `backdrop-blur` has no cheap equivalent without the capture.
* Reduced motion (`ANIMATOR_DURATION_SCALE == 0`): `LgRoot.still` -> `LgGlass.step(still = true)` pins every spring to its target
  (no hover/press growth, no pull, no flash), the badge shows still centred text.

---------------------------------------------------------------------------------------------------------------------------

## 6. Self-check (AGSL compiles at runtime)

`LgSelfCheck.run(ctx)` (called from `MainActivity.onCreate`, on a background thread) builds every program in `LgShaders.all()`
inside try/catch and sets every uniform `LgUniforms.apply` / `LgControlUniforms.apply` writes, so a **compile error or a mistyped
uniform name is logged on first launch**: DevLog events `lg-selfcheck`, `lg-shader-compile`, `lg-uniform` (batched to the laptop's
`api/diag` -> `~/.cache/ink/diag.jsonl`), a `lg_selfcheck` post to `api/diag`, and logcat tag `LiquidGlass`. The gallery prints the
result and any `LgShaderRepo.problems` at its top. First thing to check after install: `grep lg- ~/.cache/ink/diag.jsonl`.

## 7. Gallery

Settings -> About -> **long-press the version row** opens `LiquidGlassGallery` (a full-screen dialog; its own root and capture).
Toggles: colourful test image / Ink's black home grid, "Animate" (moving backdrop = live-glass cost), "CSS look" (forces the
fallback). Shows every ported component: button sizes/tints/icon/disabled/no pull, tinted + label swap + pulse, two buttons 4 dp
apart (cohesion), groups (tinted, clear, stacked, nested), cards (frosted, clear), badges, and the controls' shader (a thumb over a
track). Scroll the page: the glass moves over a still backdrop. The top line is the Choreographer frame-time readout (avg ms/fps,
worst of the last 120 frames).

## 8. Performance (reasoned, not measured: no device available)

Target: 120 Hz on the Pad 7 (Adreno, 3200x2136, density ~3).
* Static scene: no Kotlin work per frame (no loop, no invalidation); HWUI replays recorded display lists. Whether HWUI re-runs the
  RenderEffect of an unchanged glass layer on a frame where only something else changed is up to the driver; the lean shader is
  ~35 ALU-heavy lines per pixel in the body and returns after two texture-free lines (shadow + mask) for the ring outside the body,
  so a button costs roughly `(w + 2 padX) * (h + padTop + padBottom)` device px of a light shader (a 40 dp button: ~ 130 x 110 dp
  = ~ 130k px at density 3 -> 0.3 ms-class on this GPU).
* Cost drivers per glass pixel in the body: ~12 SDF evaluations (`shape`), 3 backdrop reads (dispersion) x 4 taps when `lod > 0.25`
  (buttons: lod <= ~1 so mostly 1 tap each), mirror 9 reads when the rim mirrors (clear glass only, not tinted/card/badge).
  The card is cheaper than the kit's: one read of the pre-blurred layer instead of 32 taps; its blur (`BlurEffect`, sigma 3 dp) runs
  once per capture change over the card's area.
* One capture per root: the root layer is recorded once per frame the source changes, drawn by reference into every glass layer.
* Animating glass: one `RenderEffect` + wrapper object per glass per frame (the price of RenderEffect snapshotting uniforms), ~80 JNI
  uniform writes (string-keyed) per glass-frame. With a handful of moving glasses that is microseconds; if profiling shows it, the next
  step is grouping uniforms by what changed.
* The loop (`LgRoot.drive`) sleeps on a channel while nothing moves; `live` is free (the capture is live by construction).
* Measure: gallery readout (Choreographer) with "Animate" on, then scroll; compare avg/worst with "CSS look" on.
  **Results: not measured (no device).**

## 9. Risks / things to check first on the device

1. **AGSL compile errors** (largest risk): the shader was reviewed against AGSL/SkSL-ES2 rules by hand only. Check `lg-selfcheck`.
   If a variant fails, buttons/cards fall back to the CSS look and the failing program is named in the log.
2. RenderEffect coordinate space: the shader assumes `fragCoord` = pixel in the glass layer (top-left origin), as Kyant's shaders do.
3. Whether HWUI refreshes a glass layer when only the nested capture layer changed (scroll under static glass). If not: bump
   `LgGlass.tick` from the source's draw (hook in `liquidGlassSource`).
4. `uBack.eval` sampling is bilinear on an offscreen layer; coordinates are snapped to whole px in `drawGlass` to avoid shimmer.
5. Window insets/dialogs: a glass in a different window than its source shows nothing of it (needs its own root).
6. `LgGlass` press light/flash are fed by an Initial-pass `pointerInput` on each glass: cards behind buttons light with them (see table).
7. Cohesion needs both buttons' lens (`lensReady`); the first frame after composition has no neighbours.
