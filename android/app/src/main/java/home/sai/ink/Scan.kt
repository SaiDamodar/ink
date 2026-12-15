package home.sai.ink

import android.app.Activity
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult

/** ML Kit document scanner -> PDF Uri handed to [onPdf]. Returns the launcher; call it to start a scan. Cancel is a silent no-op, errors toast. */
@Composable
fun rememberDocScanner(onPdf: (Uri) -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val cb = rememberUpdatedState(onPdf)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val u = GmsDocumentScanningResult.fromActivityResultIntent(r.data)?.pdf?.uri
        if (u != null) cb.value(u) else GlassToast.makeText(ctx, "Scan returned no PDF", Toast.LENGTH_LONG).show()
    }
    return {
        val act = ctx as? Activity
        if (act == null) GlassToast.makeText(ctx, "Scanner unavailable", Toast.LENGTH_LONG).show()
        else GmsDocumentScanning.getClient(GmsDocumentScannerOptions.Builder().setGalleryImportAllowed(true)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF).setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL).build())
            .getStartScanIntent(act).addOnSuccessListener { launcher.launch(IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener { GlassToast.makeText(ctx, "Scanner failed: ${it.message}", Toast.LENGTH_LONG).show() }
    }
}
