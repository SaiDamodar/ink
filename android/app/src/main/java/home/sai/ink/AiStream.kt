package home.sai.ink

import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Streaming twin of Api.slow for the laptop's /api/chat/stream and /api/magic/stream (SSE-style `data: {json}` lines:
 *  {"d": "<delta>"} per piece, then one {"done": true, "md": ..., ...} with the same fields the plain endpoint returns). */
object AiStream {
    /** Pushes UI updates at most every [MIN_GAP_MS] so a fast model doesn't cause a recomposition storm. */
    const val MIN_GAP_MS = 32L

    class Throttle(private val publish: (String) -> Unit) {
        private val sb = StringBuilder()
        private var last = 0L
        @Synchronized fun add(d: String) {
            sb.append(d)
            val now = System.nanoTime() / 1_000_000
            if (now - last >= MIN_GAP_MS) { last = now; publish(sb.toString()) }
        }
        @Synchronized fun text() = sb.toString()
    }

    /** Runs [path] as a stream; [onDelta] is called on a background thread per piece. Returns the final JSON.
     *  Cancelling the coroutine closes the socket, which makes the laptop stop reading from the model.
     *  Throws Api.HttpError(404) when the server predates streaming (caller falls back to Api.slow). */
    suspend fun run(base: String, path: String, body: JSONObject, onDelta: (String) -> Unit): JSONObject = suspendCancellableCoroutine { cont ->
        val c = URL(Net.preferred(base) + "/" + path).openConnection() as HttpURLConnection   // the same base the last sync reached
        cont.invokeOnCancellation { runCatching { c.disconnect() } }
        thread(name = "ai-stream", isDaemon = true) {
            try {
                c.requestMethod = "POST"; c.connectTimeout = 15000; c.readTimeout = 120000
                Auth.key.takeIf { it.isNotEmpty() }?.let { c.setRequestProperty("Authorization", "Bearer $it") }
                c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("Accept", "text/event-stream")
                c.doOutput = true; c.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = c.responseCode
                if (code >= 400) {
                    val err = c.errorStream?.use { String(it.readBytes()) } ?: ""
                    if (code == 401 && System.currentTimeMillis() > Auth.snoozedUntil) Auth.needed.value = true
                    throw Api.HttpError(code, err)
                }
                val acc = StringBuilder()
                var fin: JSONObject? = null
                c.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                    while (true) {
                        val line = r.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val j = try { JSONObject(line.substring(5).trim()) } catch (_: Exception) { continue }
                        if (j.has("d")) { val d = j.getString("d"); acc.append(d); onDelta(d) }
                        if (j.optBoolean("done")) { fin = j; break }
                    }
                }
                val f = fin ?: if (acc.isNotEmpty()) JSONObject().put("md", acc.toString()) else throw java.io.IOException("stream ended early")
                if (f.has("error")) throw Exception(f.optString("error"))
                cont.resume(f)
            } catch (e: Throwable) {
                if (cont.isActive) cont.resumeWithException(e)
            } finally { runCatching { c.disconnect() } }
        }
    }

    /** True when [e] means "this server has no /stream route" (older ink-server build). */
    fun unsupported(e: Throwable) = e is Api.HttpError && e.code == 404
}
