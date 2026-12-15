package home.sai.ink

import android.content.Intent
import androidx.compose.runtime.*

/** `ink://open?f=<folder>&n=<note>` (f omitted or empty = Home). Opened through App's normal note-open path. */
object DeepLink {
    val target = mutableStateOf<NoteRef?>(null)

    fun url(r: NoteRef): String = android.net.Uri.Builder().scheme("ink").authority("open").appendQueryParameter("f", r.folder).appendQueryParameter("n", r.name).build().toString()

    /** True when [i] was an ink:// link (consumed). */
    fun take(i: Intent?): Boolean {
        val u = i?.data?.takeIf { i.action == Intent.ACTION_VIEW && it.scheme == "ink" && it.host == "open" } ?: return false
        val n = u.getQueryParameter("n")?.takeIf { it.isNotBlank() } ?: return true
        target.value = NoteRef(u.getQueryParameter("f").orEmpty(), n)
        return true
    }
}

@Composable
fun DeepLinkEffect(store: Store, onOpen: (NoteRef) -> Unit) {
    val r = DeepLink.target.value ?: return
    LaunchedEffect(r) {
        DeepLink.target.value = null
        if (store.meta(r)?.deleted == false) onOpen(r)
    }
}
