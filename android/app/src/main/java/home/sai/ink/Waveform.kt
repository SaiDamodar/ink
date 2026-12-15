package home.sai.ink

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import java.io.File

/** MediaRecorder.getMaxAmplitude() (0..32767) -> 0..255, sqrt-scaled so quiet speech is still visible. */
fun ampToByte(a: Int): Int = (Math.sqrt(a.coerceIn(0, 32767) / 32767.0) * 255).toInt()

fun waveFile(audio: File) = File(audio.path + ".wave")

fun saveWave(audio: File, samples: List<Int>) {
    try { if (samples.isNotEmpty()) waveFile(audio).writeBytes(ByteArray(samples.size) { samples[it].toByte() }) } catch (_: Exception) { }
}

fun loadWave(audio: File): ByteArray? = try { waveFile(audio).takeIf { it.exists() }?.readBytes()?.takeIf { it.isNotEmpty() } } catch (_: Exception) { null }

/** Rolling bars for the most recent [visible] samples, newest at the right. */
@Composable
fun LiveWaveform(samples: List<Int>, color: Color, modifier: Modifier = Modifier, visible: Int = 40) {
    Canvas(modifier) {
        val n = samples.size
        val step = size.width / visible
        for (i in 0 until visible) {
            val si = n - visible + i
            val v = if (si >= 0) samples[si] / 255f else 0f
            val h = (v * size.height).coerceAtLeast(2f)
            val x = step * i + step / 2
            drawLine(color, Offset(x, (size.height - h) / 2), Offset(x, (size.height + h) / 2), strokeWidth = step * 0.6f, cap = StrokeCap.Round)
        }
    }
}

/** Playback waveform: bars up to [progress] (0..1) are [played]-tinted; tap or drag calls [onSeek] with a 0..1 fraction. */
@Composable
fun SeekWaveform(data: ByteArray, progress: Float, played: Color, rest: Color, onSeek: (Float) -> Unit, modifier: Modifier = Modifier) {
    Canvas(modifier.pointerInput(Unit) {
        detectTapGestures { onSeek((it.x / size.width).coerceIn(0f, 1f)) }
    }.pointerInput(Unit) {
        detectDragGestures { change, _ -> change.consume(); onSeek((change.position.x / size.width).coerceIn(0f, 1f)) }
    }) {
        val bars = (size.width / 6f).toInt().coerceAtLeast(1)
        val step = size.width / bars
        for (i in 0 until bars) {
            // peak of the samples that fall into this bar
            val from = i * data.size / bars
            val to = ((i + 1) * data.size / bars).coerceAtLeast(from + 1).coerceAtMost(data.size)
            var peak = 0
            for (j in from until to) peak = maxOf(peak, data[j].toInt() and 0xFF)
            val h = (peak / 255f * size.height).coerceAtLeast(2f)
            val x = step * i + step / 2
            drawLine(if ((i + 0.5f) / bars <= progress) played else rest, Offset(x, (size.height - h) / 2), Offset(x, (size.height + h) / 2),
                strokeWidth = step * 0.6f, cap = StrokeCap.Round)
        }
    }
}
