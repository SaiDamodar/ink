package home.sai.ink.lg

import android.content.Context
import android.graphics.RuntimeShader
import android.os.Build
import home.sai.ink.DevLog
import org.json.JSONObject

/**
 * AGSL compiles at runtime, so a syntax slip only shows on a device. At launch this builds every program the engine owns
 * (each [LgShaders] variant and the controls' shader) and sets every uniform [LgUniforms] / [LgControlUniforms] writes with a
 * default lens, so a compile error or a mistyped uniform name is logged: DevLog `lg-selfcheck` / `lg-shader-compile` /
 * `lg-uniform` (api/diag on the laptop) and logcat tag `LiquidGlass`. The result is also in [LgSelfCheck.report] for the gallery.
 */
object LgSelfCheck {
    @Volatile var report: List<String> = emptyList()
    @Volatile var done = false

    fun run(ctx: Context) {
        if (done) return
        done = true
        Thread {
            val out = ArrayList<String>()
            if (Build.VERSION.SDK_INT < 33) {
                out += "API ${Build.VERSION.SDK_INT} < 33: no RuntimeShader, glass uses the CSS-equivalent fallback"
            } else {
                for ((name, src) in LgShaders.all()) {
                    try {
                        val s = RuntimeShader(src)
                        // Every uniform the Kotlin side writes must exist in the program.
                        val before = LgShaderRepo.problems.size
                        if (name == "control") {
                            LgControlUniforms.apply(s, LgShaderRepo.guard, LgControlPhysics.LensState(), 100f, 60f, 1f, 2f, LgTokens.dark)
                        } else {
                            val v = LgShaders.Variant(blob = name.contains("blob"), near = name.contains("near"))
                            LgUniforms.apply(s, v, LgLens().also { it.unit = 1f }, LgFrame(), LgShaderRepo.guard)
                        }
                        val bad = LgShaderRepo.problems.size - before
                        out += if (bad == 0) "$name: ok (${src.length} chars)" else "$name: compiled, $bad uniform problem(s) (see lg-uniform)"
                    } catch (e: Throwable) {
                        out += "$name: COMPILE FAILED: ${e.message}"
                        LgShaderRepo.report("lg-shader-compile", "$name: ${e.message}")
                    }
                }
            }
            // Phase 2C: the page turn's own programs (gather lean, wave).
            if (Build.VERSION.SDK_INT >= 33) for ((name, src, set) in LgMotionShaders.all()) {
                try {
                    val sh = RuntimeShader(src)
                    val before = LgShaderRepo.problems.size
                    set(sh)
                    val bad = LgShaderRepo.problems.size - before
                    out += if (bad == 0) "$name: ok (${src.length} chars)" else "$name: compiled, $bad uniform problem(s) (see lg-uniform)"
                } catch (e: Throwable) {
                    out += "$name: COMPILE FAILED: ${e.message}"
                    LgShaderRepo.report("lg-shader-compile", "$name: ${e.message}")
                }
            }
            report = out
            DevLog.ev("lg-selfcheck", "api" to Build.VERSION.SDK_INT, "result" to out.joinToString(" | "))
            android.util.Log.i("LiquidGlass", "self-check: " + out.joinToString(" | "))
            try { home.sai.ink.Diag.post(ctx.applicationContext, JSONObject().put("lg_selfcheck", out.joinToString(" | "))) } catch (_: Throwable) {}
        }.apply { isDaemon = true; name = "lg-selfcheck"; start() }
    }
}
