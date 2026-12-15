package home.sai.ink

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * App lock + per-note lock. A UI gate only: notes stay plain JSON on disk, sync is untouched, and there is no
 * FLAG_SECURE, because the Watchtower app's FocusGuard feed screenshots the tablet and the laptop reads the notes.
 */
object AppLock {
    val appLocked = mutableStateOf(false)
    /** Locked notes opened since the app last went to the background. */
    val unlocked = mutableStateOf<Set<String>>(emptySet())
    private var stoppedAt = 0L

    fun onStop() { stoppedAt = SystemClock.elapsedRealtime(); unlocked.value = emptySet() }
    fun onStart(prefs: Prefs) {
        if (prefs.appLock && stoppedAt != 0L && SystemClock.elapsedRealtime() - stoppedAt > 60_000) appLocked.value = true
    }

    private fun hash(salt: String, pin: String) =
        MessageDigest.getInstance("SHA-256").digest((salt + pin).toByteArray()).joinToString("") { "%02x".format(it) }
    fun setPin(prefs: Prefs, pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        prefs.pinSalt = salt; prefs.pinHash = hash(salt, pin)
    }
    fun checkPin(prefs: Prefs, pin: String) =
        prefs.pinHash.isNotEmpty() && MessageDigest.isEqual(hash(prefs.pinSalt, pin).toByteArray(), prefs.pinHash.toByteArray())

    /** Something to unlock with exists: an app PIN, or a device screen lock for the system prompt. */
    fun canGate(ctx: Context, prefs: Prefs) =
        prefs.pinHash.isNotEmpty() || ctx.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    /** Framework prompt: biometric (weak ok) or the device PIN/pattern/password. */
    @Suppress("DEPRECATION")
    fun prompt(ctx: Context, title: String, onOk: () -> Unit, onFail: (CharSequence) -> Unit) {
        val b = BiometricPrompt.Builder(ctx).setTitle(title)
        if (Build.VERSION.SDK_INT >= 30)
            b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        else b.setDeviceCredentialAllowed(true)
        b.build().authenticate(CancellationSignal(), ctx.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = onOk()
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) { onFail(errString ?: "") }
        })
    }
}

/** Full-screen gate. [onCancel] (notes only) adds a Back route out; the app-level gate has none. */
@Composable
fun LockScreen(prefs: Prefs, title: String, onCancel: (() -> Unit)? = null, onUnlocked: () -> Unit) {
    val ctx = LocalContext.current
    var pin by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    val hasPin = prefs.pinHash.isNotEmpty()
    fun ask() { try { AppLock.prompt(ctx, title, onUnlocked) { msg = it.toString() } } catch (e: Exception) { msg = "System unlock unavailable" } }
    if (onCancel != null) BackHandler { onCancel() }
    LaunchedEffect(Unit) { ask() }
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Ic(R.drawable.nw_lock_closed, 48.dp)
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp, bottom = 24.dp))
        Button({ ask() }) { Text("Unlock with fingerprint or screen lock") }
        if (hasPin) {
            OutlinedTextField(pin, { pin = it.filter(Char::isDigit).take(8); msg = "" }, Modifier.padding(top = 24.dp), singleLine = true, label = { Text("App PIN") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), visualTransformation = PasswordVisualTransformation())
            Button({ if (AppLock.checkPin(prefs, pin)) onUnlocked() else { msg = "Wrong PIN"; pin = "" } }, Modifier.padding(top = 8.dp), enabled = pin.length >= 4) { Text("Unlock with PIN") }
        }
        if (msg.isNotEmpty()) Text(msg, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp))
        if (onCancel != null) TextButton(onCancel, Modifier.padding(top = 8.dp)) { Text("Back") }
    }
}

/** Choose a 4-8 digit PIN (typed twice). */
@Composable
fun SetPinDialog(prefs: Prefs, onDone: (Boolean) -> Unit) {
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    val ok = a.length in 4..8 && a == b
    AlertDialog({ onDone(false) }, title = { Text("Set app PIN") },
        text = {
            Column {
                val kb = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                OutlinedTextField(a, { a = it.filter(Char::isDigit).take(8) }, singleLine = true, label = { Text("4-8 digits") }, keyboardOptions = kb, visualTransformation = PasswordVisualTransformation())
                OutlinedTextField(b, { b = it.filter(Char::isDigit).take(8) }, Modifier.padding(top = 8.dp), singleLine = true, label = { Text("Repeat PIN") }, keyboardOptions = kb, visualTransformation = PasswordVisualTransformation())
            }
        },
        confirmButton = { TextButton({ AppLock.setPin(prefs, a); onDone(true) }, enabled = ok) { Text("Save") } },
        dismissButton = { TextButton({ onDone(false) }) { Text("Cancel") } })
}
