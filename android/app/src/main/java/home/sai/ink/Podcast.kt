package home.sai.ink

import android.media.MediaPlayer
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

private val POD_SPEEDS = listOf(1f, 1.25f, 1.5f, 2f, 0.75f)

/** "Listen to summary": asks the laptop for a spoken revision summary (POST api/podcast, poll GET api/podcast),
 *  downloads the m4a to cacheDir and plays it. Shown only while [onClose] hasn't been called. */
@Composable
fun PodcastBar(prefs: Prefs, ref: NoteRef, modifier: Modifier, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var status by remember { mutableStateOf("Preparing… (~1 min)") }
    var file by remember { mutableStateOf<File?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    var pos by remember { mutableIntStateOf(0) }
    var dur by remember { mutableIntStateOf(1) }
    var speed by remember { mutableFloatStateOf(prefs.playSpeed) }

    var asking by remember { mutableStateOf(false) }   // options dialog (length + voice)
    var regen by remember { mutableStateOf(false) }
    var run by remember { mutableIntStateOf(0) }       // 0 = probing for an already-made podcast; bumped by Generate / Regenerate
    var voices by remember { mutableStateOf(emptyList<String>()) }
    val opts = { "length=" + GenOpts.get(ctx, "podcast", "len", "auto") + "&voice=" + GenOpts.get(ctx, "podcast", "voice", "female") }

    LaunchedEffect(ref, run) {
        val api = Api(prefs.server)
        if (run == 0) {
            voices = withContext(Dispatchers.IO) { runCatching { JSONObject(api.json("GET", "api/podcast/voices")).getJSONArray("voices").let { a -> List(a.length()) { a.getString(it) } } }.getOrDefault(emptyList()) }
            val ready = withContext(Dispatchers.IO) { runCatching { JSONObject(api.json("GET", "api/podcast?" + api.q(ref.folder, ref.name) + "&" + opts())).optString("status") == "ready" }.getOrDefault(false) }
            if (!ready) { asking = true; return@LaunchedEffect }
        }
        player?.release(); player = null; playing = false; pos = 0; status = "Preparing… (~1 min)"
        val f = try {
            withContext(Dispatchers.IO) {
                var r = JSONObject(api.json("POST", "api/podcast", JSONObject().put("f", ref.folder).put("n", ref.name)
                    .put("length", GenOpts.get(ctx, "podcast", "len", "auto")).put("voice", GenOpts.get(ctx, "podcast", "voice", "female")).put("regen", regen)))
                regen = false
                var tries = 0
                while (r.optString("status") == "running" && tries++ < 120) {
                    delay(3000)
                    r = JSONObject(api.json("GET", "api/podcast?" + api.q(ref.folder, ref.name) + "&" + opts()))
                }
                if (r.optString("status") != "ready") throw Exception(r.optString("error").ifEmpty { "timed out" })
                val out = File(ctx.cacheDir, "podcast/${ref.folder.replace('/', '_')}_${ref.name}.m4a").apply { parentFile?.mkdirs() }
                out.writeBytes(api.call("GET", r.getString("url"), timeout = 20000))
                out
            }
        } catch (e: Exception) {
            val msg = if (e is Api.HttpError) e.message ?: "failed" else "Laptop unreachable"
            GlassToast.makeText(ctx, msg, Toast.LENGTH_LONG).show(); onClose(); return@LaunchedEffect
        }
        file = f
        val mp = MediaPlayer().apply {
            setDataSource(f.absolutePath); prepare()
            try { playbackParams = playbackParams.setSpeed(speed) } catch (_: Exception) { }
            setOnCompletionListener { playing = false }
            start()
        }
        player = mp; dur = mp.duration.coerceAtLeast(1); playing = true
        status = ""
        while (isActive) { if (mp.isPlaying) pos = mp.currentPosition; delay(300) }
    }
    DisposableEffect(Unit) { onDispose { player?.release(); player = null } }

    if (asking) AlertDialog({ asking = false; if (player == null) onClose() }, title = { Text("Podcast") }, confirmButton = {},
        text = { GenOptionsForm("podcast", regen, voices) { asking = false; run++ } },
        dismissButton = { TextButton({ asking = false; if (player == null) onClose() }) { Text("Cancel") } })
    GlassSurface(modifier, RoundedCornerShape(20.dp)) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val mp = player
            if (mp == null) {
                CircularProgressIndicator(Modifier.size(20.dp).padding(2.dp), strokeWidth = 2.dp)
                Text(status, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelLarge)
            } else {
                IconButton({ if (mp.isPlaying) { mp.pause(); playing = false } else { mp.start(); playing = true } }) {
                    Ic(if (playing) R.drawable.nw_pause else R.drawable.nw_play)
                }
                Slider(pos.toFloat(), { pos = it.toInt(); mp.seekTo(pos) }, Modifier.width(200.dp), valueRange = 0f..dur.toFloat())
                TextButton({
                    speed = POD_SPEEDS[(POD_SPEEDS.indexOf(speed) + 1) % POD_SPEEDS.size]; prefs.playSpeed = speed
                    val was = mp.isPlaying
                    try { mp.playbackParams = mp.playbackParams.setSpeed(speed) } catch (_: Exception) { }
                    if (!was) try { mp.pause() } catch (_: Exception) { }   // setSpeed() auto-resumes a paused player
                }) { Text("${speed}x") }
            }
            if (player != null) IconButton({ regen = true; asking = true }) { Text("↻") }
            IconButton(onClose) { Text("✕") }
        }
    }
}
