package home.sai.ink

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.HandlerThread
import kotlin.math.hypot
import kotlin.random.Random

/** Soft looping pen-scratch (Prefs.penSound): a ~0.5 s band-passed noise loop in a MODE_STATIC AudioTrack, volume following pen speed.
 *  All AudioTrack work runs on its own thread; the input thread only writes @Volatile fields. */
class PenSound {
    @Volatile private var down = false
    @Volatile private var speed = 0f          // px/ms, smoothed
    @Volatile private var lastMove = 0L
    @Volatile private var dead = false
    private var lx = 0f; private var ly = 0f; private var lt = 0L
    private var th: HandlerThread? = null; private var h: Handler? = null
    private var track: AudioTrack? = null; private var playing = false; private var vol = 0f

    fun start(x: Float, y: Float, t: Long) {
        if (dead) return
        lx = x; ly = y; lt = t; speed = 0f; down = true; lastMove = android.os.SystemClock.uptimeMillis()
        if (h == null) { th = HandlerThread("pensound").also { it.start() }; h = Handler(th!!.looper) }
        h!!.removeCallbacks(tick); h!!.post(tick)
    }

    fun move(x: Float, y: Float, t: Long) {
        if (!down) return
        val dt = t - lt; if (dt <= 0) return
        speed += (hypot(x - lx, y - ly) / dt - speed) * 0.3f
        lx = x; ly = y; lt = t; lastMove = android.os.SystemClock.uptimeMillis()
    }

    fun stop() { down = false }

    fun release() {
        dead = true; down = false
        h?.post { track?.release(); track = null; th?.quit() }
        h = null
    }

    private val tick: Runnable = object : Runnable {
        override fun run() {
            val hd = h ?: return
            if (track == null && !dead) track = build()
            val tr = track ?: return
            val moving = down && android.os.SystemClock.uptimeMillis() - lastMove < 90
            val target = if (moving) (speed * 0.35f).coerceIn(0.04f, 0.5f) else 0f
            vol += (target - vol) * 0.3f
            if (down || vol > 0.01f) {
                tr.setVolume(vol)
                if (!playing) { tr.play(); playing = true }
                hd.postDelayed(this, 25)
            } else if (playing) { tr.pause(); playing = false; vol = 0f }
        }
    }

    private fun build(): AudioTrack? = try {
        val rate = 22050; val n = rate / 2
        val buf = ShortArray(n); val rnd = Random(7)
        var lp = 0f; var hp = 0f; var prev = 0f
        for (pass in 0..1) for (i in 0 until n) {      // second pass starts with warm filter state, so the loop seam is smooth
            val w = rnd.nextFloat() * 2 - 1
            lp += (w - lp) * 0.45f                       // low-pass ~4 kHz
            hp += lp - prev; prev = lp; hp *= 0.85f      // high-pass ~400 Hz
            if (pass == 1) buf[i] = (hp * 9000f).coerceIn(-32000f, 32000f).toInt().toShort()
        }
        AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(n * 2).build()
            .also { it.write(buf, 0, n); it.setLoopPoints(0, n, -1); it.setVolume(0f) }
    } catch (_: Exception) { dead = true; null }
}
