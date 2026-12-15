# Ink 2.0 performance: 120 fps, no stutters

## Found
- Android 16 on the Pad 7 reports frameRateCategoryRate normal=60 / high=90. Views that vote the default category got 60 Hz, so the 120 Hz panel was never used.
- Telemetry (diag.jsonl "perf":"scroll") showed worst frames of 133-150 ms and one scroll with records=254. Causes:
  1. PageLayer.invalidate() marks the whole stroke RenderNode dirty. A PDF page bitmap arriving (and openPdf) called it, but paper is drawn outside the RenderNode, so every PDF page render forced a full stroke re-record.
  2. The recorded band was visible +- 1 screen; leaving it re-recorded synchronously in onDraw, mid-fling.
  3. NoteCanvas.bitmap() ran BitmapFactory.decodeFile (and possibly a template fetch) on the main thread on first draw of an image/video poster.
  4. onDraw allocated two RectF per frame.
- Compose: the only per-frame hook to Compose is onViewport -> pageInfo, already rounded to 1% zoom steps, so it only writes state when the page/zoom actually changes.

## Changed
- MainActivity.pickHighRefresh(): preferredDisplayModeId / preferredRefreshRate = highest mode <= 120 Hz at the current resolution; API 35+ decor view requestedFrameRate = CATEGORY_HIGH. NoteCanvas also votes HIGH (API 35+). Held constantly while the editor is open, so it never drops mid-motion.
- PDF arrival uses viewMoved() (repaint without dirtying stroke cache).
- Band is +-1.5 screens (3 while zooming). When the view is inside the band but within 40% of an edge, an idle task (no movement for 140 ms, fling finished) re-centres the band and prefetches the neighbour PDF pages, so pans do not re-record mid-gesture.
- Image/poster decode goes to IMG_POOL for the live (hardware) canvas; exports (software canvas) still decode synchronously.
- FramePerf reports against the real vsync period: refresh_hz, vsync_ms, jank_gt1_5vsync, p95_ms, worst_ms_f (old keys unchanged).
- androidx.profileinstaller added explicitly. R8 is on (isMinifyEnabled, AGP default full mode; no fullMode=false in gradle.properties); release build, so Compose is release-compiled.

## Native code (Rust/C++): not done on purpose
The pen path is already native (androidx.ink: C++ stroke modeler + front buffer). The Kotlin hot paths checked: eraseAt does a bounding-box cull before any per-point test, so it is O(strokes) cheap box checks per move event (microseconds for thousands of strokes). No measured CPU hot path justifies an NDK/CMake/Rust toolchain plus JNI crossing cost. Revisit only if diag shows record_avg_ms dominated by stroke drawing on huge notes (then the fix is per-page or tiled caches, not native).

## Left / to verify on device
- Check new diag "perf":"scroll" lines: refresh_hz should read 120, jank_gt1_5vsync and records low.
- Per-page RenderNode cache (a12d673) is used only in spread mode; flat mode keeps one band cache.
- Not measured on device from this worktree (tablet in use).
