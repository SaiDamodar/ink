package home.sai.ink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import java.io.File

object Video {
    const val MAX_BYTES = 200L * 1024 * 1024
    fun poster(file: String) = "$file.poster.jpg"
    fun fmt(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

    /** Copy a picked video into the note's assets plus a poster frame; the element's `text` holds the "m:ss" duration.
     *  Throws IllegalStateException("too big") past MAX_BYTES; returns null when the file can't be read/decoded. */
    fun import(ctx: Context, store: Store, r: NoteRef, uri: Uri, x: Float, y: Float): Element? {
        val id = "vid" + java.lang.Long.toString(System.currentTimeMillis(), 36)
        val dir = store.assets(r).apply { mkdirs() }
        val dst = File(dir, "$id.mp4")
        var total = 0L
        try {
            ctx.contentResolver.openInputStream(uri)?.use { ins ->
                dst.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = ins.read(buf); if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) throw IllegalStateException("too big")
                        out.write(buf, 0, n)
                    }
                }
            } ?: return null
        } catch (e: Exception) { dst.delete(); if (e is IllegalStateException) throw e; return null }
        val mmr = MediaMetadataRetriever()
        val frame: Bitmap?; val dur: Long
        try {
            mmr.setDataSource(dst.path)
            dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            frame = mmr.getFrameAtTime(minOf(1_000_000L, dur * 500), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Exception) { dst.delete(); return null } finally { mmr.release() }
        if (frame == null) { dst.delete(); return null }
        val scale = minOf(1f, 1280f / maxOf(frame.width, frame.height))
        val bmp = if (scale < 1f) Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt(), (frame.height * scale).toInt(), true) else frame
        File(dir, poster("$id.mp4")).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        store.meta(r)?.let { it.assetsDirty = true }; store.save()
        val w = 600f
        return Element(id = id, type = "video", x = (x - w / 2).coerceIn(0f, PAGE_W - w), y = y, w = w, h = w * bmp.height / bmp.width, file = "$id.mp4", text = fmt(dur))
    }
}

/** Player laid over the element's screen rect: VideoView + play/pause, seek bar, close. */
class VideoOverlay(ctx: Context, private val path: String, private val onClose: () -> Unit) : FrameLayout(ctx) {
    private val vv = VideoView(ctx)
    private val seek = SeekBar(ctx)
    private val play = ImageButton(ctx)
    private val sub = TextView(ctx).apply { setTextColor(Color.WHITE); setBackgroundColor(0x99000000.toInt()); textSize = 15f; gravity = Gravity.CENTER; setPadding(12, 4, 12, 4); visibility = View.GONE }
    private var cues = Subtitles.load(path)
    private var mp: android.media.MediaPlayer? = null
    private var speed = 1f
    private val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
    private val spd = TextView(ctx).apply { text = "1x"; setTextColor(Color.WHITE); setPadding(20, 0, 20, 0) }
    private lateinit var bar: LinearLayout
    private val hide = Runnable { if (vv.isPlaying && !seek.isPressed) bar.animate().alpha(0f).setDuration(300).start() }
    /** Controls fade after 3s of playback; a tap on the video brings them back. */
    private fun showBar() { bar.animate().cancel(); bar.alpha = 1f; removeCallbacks(hide); postDelayed(hide, 3000) }
    private fun setSpeed(x: Float) {
        speed = x; spd.text = (if (x % 1f == 0f) x.toInt().toString() else x.toString()) + "x"
        val m = mp ?: return; val was = vv.isPlaying
        runCatching { m.playbackParams = m.playbackParams.setSpeed(x); if (!was) vv.pause() }
    }
    private val tick = object : Runnable {
        override fun run() { sub.text = Subtitles.at(cues, vv.currentPosition.toLong()).also { sub.visibility = if (it == null) View.GONE else View.VISIBLE }; if (!seek.isPressed) seek.progress = vv.currentPosition; play.setImageResource(if (vv.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play); postDelayed(this, 250) }
    }
    init {
        setBackgroundColor(Color.BLACK); isClickable = true   // swallow touches so the canvas underneath doesn't scroll/draw
        addView(vv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(0x99000000.toInt()) }
        play.setBackgroundColor(Color.TRANSPARENT); play.setOnClickListener { if (vv.isPlaying) vv.pause() else vv.start(); showBar() }
        val close = ImageButton(ctx).apply { setImageResource(android.R.drawable.ic_menu_close_clear_cancel); setBackgroundColor(Color.TRANSPARENT); setOnClickListener { onClose() } }
        val cc = TextView(ctx).apply { text = "CC"; setTextColor(Color.WHITE); setPadding(20, 0, 20, 0); setOnClickListener { pickSubtitles() } }
        bar.addView(play, LinearLayout.LayoutParams(-2, -2))
        bar.addView(seek, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(spd, LinearLayout.LayoutParams(-2, -2))
        bar.addView(cc, LinearLayout.LayoutParams(-2, -2))
        bar.addView(close, LinearLayout.LayoutParams(-2, -2))
        addView(sub, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { bottomMargin = 120 })
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        spd.setOnClickListener { setSpeed(speeds[(speeds.indexOf(speed).let { if (it < 0) 2 else it } + 1) % speeds.size]); showBar() }
        vv.setOnTouchListener { _, ev -> if (ev.action == android.view.MotionEvent.ACTION_UP) showBar(); true }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) { vv.seekTo(p); showBar() } }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        vv.setOnPreparedListener { mp = it; seek.max = vv.duration; vv.start(); if (speed != 1f) setSpeed(speed); showBar() }
        vv.setOnCompletionListener { seek.progress = seek.max; showBar() }
        vv.setOnErrorListener { _, _, _ -> onClose(); true }
        vv.setVideoPath(path)
    }
    /** CC: pick a .vtt / .srt file; it's kept beside the video so it's there next time. */
    private fun pickSubtitles() {
        val act = context as? androidx.activity.ComponentActivity ?: return
        var launcher: androidx.activity.result.ActivityResultLauncher<Array<String>>? = null
        launcher = act.activityResultRegistry.register("vsub" + System.nanoTime(), androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
            launcher?.unregister()
            val txt = uri?.let { runCatching { context.contentResolver.openInputStream(it)?.use { s -> s.readBytes().toString(Charsets.UTF_8) } }.getOrNull() }
            if (txt != null) {
                if (Subtitles.save(path, txt)) { cues = Subtitles.load(path); GlassToast.makeText(context, "Subtitles loaded", android.widget.Toast.LENGTH_SHORT).show() }
                else GlassToast.makeText(context, "No WebVTT/SRT cues found in that file", android.widget.Toast.LENGTH_LONG).show()
            }
        }
        launcher.launch(arrayOf("*/*"))
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); removeCallbacks(hide); vv.stopPlayback(); super.onDetachedFromWindow() }
}
