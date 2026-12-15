package home.sai.ink

import android.app.Application
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class InkApp : Application() {
    lateinit var store: Store
    /** 2026-10-28: a native model's thread pool spawned ~8000 threads within 2 s of opening a note, so every
     *  launch died (pthread_create OOM, no Java trace). A start that dies inside 30 s leaves boot.inflight
     *  behind; the next start then keeps the native shape/prediction models off.
     *  2026-11-07: "a new build gets a fresh try" crashed 1.9.43 on its first note open, so the models stay off
     *  until NATIVE_GEN is bumped by a build that actually fixes them. */
    private fun nativeSafeMode() {
        val boot = java.io.File(filesDir, "boot.inflight")
        val ok = java.io.File(filesDir, "native.ok")
        val crashed = boot.exists()
        if (crashed) ok.delete()
        nativeOff = !(ok.exists() && ok.readText() == NATIVE_GEN)
        boot.writeText("1")
        android.os.Handler(mainLooper).postDelayed({ boot.delete() }, 30_000)
        if (crashed) scope.launch { Sync.postJson(this@InkApp, "api/diag", JSONObject().put("safe_mode", "start died inside 30 s").put("version", BuildConfigCompat.version(this@InkApp))) }
    }

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        Auth.load(this)
        nativeSafeMode()
        // crash reporter: stack trace to a file now, sent to the laptop (api/diag) on next start
        val crashFile = java.io.File(filesDir, "crash.txt")
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, e ->
            try { crashFile.writeText("${java.util.Date()} [${th.name}]\n" + android.util.Log.getStackTraceString(e) + "\nthreads: " + Thread.getAllStackTraces().keys.groupingBy { it.name.replace(Regex("\\d+"), "#") }.eachCount().entries.sortedByDescending { it.value }.take(12).joinToString { "${it.key}=${it.value}" }) } catch (_: Exception) {}
            prev?.uncaughtException(th, e)
        }
        if (crashFile.exists()) scope.launch {
            if (Sync.postJson(this@InkApp, "api/diag", JSONObject().put("crash", crashFile.readText()).put("version", BuildConfigCompat.version(this@InkApp))))
                crashFile.delete()
        }
        // background sync while the app is closed; foreground edits sync within ~1 s via syncSoon
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).build())
    }

    companion object {
        @Volatile var nativeOff = false
        /** Bump only in a build that fixes the native thread explosion; write it to files/native.ok to opt in. */
        const val NATIVE_GEN = "0"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private var pending: Job? = null
        fun syncSoon(ctx: Context) {
            val app = ctx.applicationContext as InkApp
            pending?.cancel()
            pending = scope.launch { delay(800); Sync.run(app, app.store) }
        }
    }
}

class SyncWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result { val app = applicationContext as InkApp; Sync.run(app, app.store); return Result.success() }
}
