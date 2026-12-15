package home.sai.ink

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp

/** Lock view: finger scroll/zoom frozen (gates live in NoteCanvas.viewLocked); two floating buttons step page by page instead. */
object ViewLock {
    fun toggle(ctx: Context, canvas: NoteCanvas): Boolean {
        canvas.viewLocked = !canvas.viewLocked
        GlassToast.makeText(ctx, if (canvas.viewLocked) "View locked" else "View unlocked", Toast.LENGTH_SHORT).show()
        return canvas.viewLocked
    }
}

/** Editor-wide page-turn hub: the open editor's canvas (volume / PageUp/PageDown keys) and the last-turn clock the lock pill brightens on. */
object PageNav {
    @Volatile var canvas: NoteCanvas? = null
    var lastTurn by mutableLongStateOf(0L)
    private var lastKeyTurn = 0L
    /** Volume keys (pref) and real-keyboard PageUp/PageDown turn pages while a note is open; null = not ours, fall through. */
    fun key(ctx: Context, e: android.view.KeyEvent, penKey: Boolean): Boolean? {
        val c = canvas ?: return null
        val kc = e.keyCode
        val (delta, src) = when {
            kc == android.view.KeyEvent.KEYCODE_VOLUME_UP && Prefs(ctx).volumeKeysTurnPages -> -1 to "volume"
            kc == android.view.KeyEvent.KEYCODE_VOLUME_DOWN && Prefs(ctx).volumeKeysTurnPages -> 1 to "volume"
            kc == android.view.KeyEvent.KEYCODE_PAGE_UP && !penKey -> -1 to "key"
            kc == android.view.KeyEvent.KEYCODE_PAGE_DOWN && !penKey -> 1 to "key"
            else -> return null
        }
        if (e.action == android.view.KeyEvent.ACTION_DOWN) {
            val now = android.os.SystemClock.uptimeMillis()
            if (e.repeatCount == 0 || now - lastKeyTurn >= 240) { lastKeyTurn = now; c.turnBy(delta, src) }
        }
        return true
    }
}

private val Glass = RoundedCornerShape(18.dp)

/** Vertical glass pill on the edge opposite the toolbar: ▲, "n / N" (tap = go to page), ▼. Long-press repeats, accelerating. ▼ on the last page adds a page. */
@Composable fun ViewLockButtons(canvas: NoteCanvas, locked: Boolean, page: Int, total: Int, onGoTo: () -> Unit, left: Boolean, topInsetDp: androidx.compose.ui.unit.Dp = 140.dp) {
    // Sai 2026-10-25: freeze also pins the screen to portrait; leaving freeze (or the note) hands rotation back
    val act = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    DisposableEffect(locked) {
        if (locked) act?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose { if (locked) act?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
    if (!locked) return
    val view = androidx.compose.ui.platform.LocalView.current
    var addedAt by remember { mutableLongStateOf(0L) }   // a double-tap on ▼ must add one page, not two
    var touchAt by remember { mutableLongStateOf(android.os.SystemClock.uptimeMillis()) }
    var dim by remember { mutableStateOf(false) }
    val turnAt = PageNav.lastTurn
    LaunchedEffect(touchAt, turnAt) { dim = false; kotlinx.coroutines.delay(3000); dim = true }
    val alpha by animateFloatAsState(if (dim) 0.30f else 0.95f, Motion.std(), label = "pillA")
    fun down() {
        if (canvas.currentPage() < canvas.doc.pages - 1 || canvas.turnPending()) canvas.turnBy(1, "lockbtn")
        else if (android.os.SystemClock.uptimeMillis() - addedAt > 700) { addedAt = android.os.SystemClock.uptimeMillis(); canvas.addPage() }
    }
    Box(Modifier.fillMaxSize().statusBarsPadding().padding(start = if (left) 4.dp else 0.dp, end = if (left) 0.dp else 4.dp, top = topInsetDp - 12.dp),
        if (left) Alignment.TopStart else Alignment.TopEnd) {
        // the 12 dp margin around the pill is part of the touch/hover area so a pen hovering near it wakes it
        Box(Modifier.padding(12.dp).pointerInput(Unit) {
            awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); touchAt = android.os.SystemClock.uptimeMillis() } }
        }) {
            Column(Modifier.graphicsLayer { this.alpha = alpha }.width(36.dp)
                .glass(Glass, tint = Color.Black, alpha = 0.78f)
                .padding(vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                PillKey(R.drawable.nw_chevron_up, "Previous page", page > 0, view, { canvas.turnBy(-1, "lockbtn") })
                Text("${page + 1}/$total", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.92f),
                    modifier = Modifier.width(36.dp).heightIn(min = 28.dp).clickable { Haptics.tick(view); onGoTo() }.wrapContentHeight(Alignment.CenterVertically),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1, softWrap = false)
                PillKey(if (page >= total - 1) R.drawable.nw_plus else R.drawable.nw_chevron_down, if (page >= total - 1) "Add page" else "Next page", true, view, { down() })
            }
        }
    }
}

@Composable private fun PillKey(icon: Int, desc: String, enabled: Boolean, view: android.view.View, act: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val s by animateFloatAsState(if (pressed) 0.88f else 1f, if (pressed) Motion.short() else Motion.bouncy(), label = "pillPress")
    val scope = rememberCoroutineScope()
    val cur by rememberUpdatedState(act)
    val on by rememberUpdatedState(enabled)
    Box(Modifier.size(36.dp, 34.dp).graphicsLayer { scaleX = s; scaleY = s }.pointerInput(Unit) {
        detectTapGestures(onPress = {
            if (!on) return@detectTapGestures
            pressed = true; Haptics.tick(view); cur()
            val job = scope.launch {
                delay(450); var iv = 300L
                while (on) { Haptics.tick(view); cur(); delay(iv); iv = (iv * 0.82f).toLong().coerceAtLeast(90L) }
            }
            tryAwaitRelease(); job.cancel(); pressed = false
        })
    }, Alignment.Center) {
        Icon(painterResource(icon), desc, Modifier.size(18.dp), tint = Color.White.copy(alpha = if (enabled) 0.92f else 0.28f))
    }
}
