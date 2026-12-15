package app.ironlog.ui.food

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.ironlog.domain.calc.ocr.LabelScan
import app.ironlog.ui.components.PhotoSource

/** Picture bytes, compared by identity: a new photo is always a new object. */
class Jpeg(val bytes: ByteArray)

/** A label photo in the food form. [sending] holds the exact picture while the user decides about sending it to Claude. */
data class LabelUi(val photo: Bitmap? = null, val busy: String? = null, val note: String? = null, val sending: Jpeg? = null)

/** What to look at after a label was read. */
internal fun labelNote(s: LabelScan): String {
    if (!s.useful) {
        return "No nutrition table found in this photo. Hold the phone straight, fill the picture with the table and avoid glare, " +
            "then try again. Nothing in the form was changed."
    }
    return listOfNotNull(
        "Filled in from the label. Compare it with the photo before saving.",
        "Fields in red weren't read, or not clearly.".takeIf { s.missing.isNotEmpty() || s.doubtful.isNotEmpty() },
        "The calories don't match the protein, carbs and fat, so one number is probably wrong.".takeUnless { s.adds },
        when {
            s.perGuessed -> "The photo doesn't show what the numbers are for. I assumed 100 g."
            s.per == null -> "The serving size wasn't read: type what one serving weighs."
            else -> null
        },
    ).joinToString(" ")
}

/** Top of the food form: fill it in from a photo of the label. */
@Composable
internal fun LabelSection(label: LabelUi, source: PhotoSource, canAsk: Boolean, onAsk: () -> Unit) {
    var large by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(source.take, Modifier.weight(1.4f).heightIn(min = 56.dp), enabled = label.busy == null) {
                Icon(Icons.Default.PhotoCamera, contentDescription = null)
                Text(if (label.photo == null) " Photo of the label" else " New photo")
            }
            OutlinedButton(source.choose, Modifier.weight(1f).heightIn(min = 56.dp), enabled = label.busy == null) {
                Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                Text(" Gallery")
            }
        }
        if (source.refused) CameraRefused()
        label.photo?.let { p ->
            Image(
                remember(p) { p.asImageBitmap() },
                contentDescription = "Photo of the label",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).clickable(onClickLabel = "Enlarge") { large = true },
            )
        }
        label.busy?.let { Busy(it) }
        label.note?.let { Text(it) }
        if (canAsk && label.photo != null && label.busy == null) {
            TextButton(onAsk, Modifier.heightIn(min = 48.dp)) { Text("Not right? Ask Claude to read it") }
        }
    }
    if (large) label.photo?.let { ZoomPhoto(it) { large = false } }
}

@Composable
internal fun CameraRefused() = Text(
    "Allow the camera in the app's system settings to take a photo, or choose one from the gallery.",
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.error,
)

@Composable
internal fun Busy(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(24.dp))
        Text(text)
    }
}

/** N12.2: what would be sent, before anything is. [jpeg] is shown from the very bytes that go out. */
@Composable
internal fun SendLabelDialog(jpeg: Jpeg, onSend: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send this photo to Claude?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SentPhoto(jpeg, Modifier.heightIn(max = 280.dp))
                Text("Only this picture is sent, without place, time or phone details. It costs about a cent on your API key.")
            }
        },
        confirmButton = { TextButton(onSend) { Text("Send") } },
        dismissButton = { TextButton(onDismiss) { Text("Don't send") } },
    )
}

@Composable
internal fun SentPhoto(jpeg: Jpeg, modifier: Modifier = Modifier) {
    val image = remember(jpeg) { BitmapFactory.decodeByteArray(jpeg.bytes, 0, jpeg.bytes.size)?.asImageBitmap() } ?: return
    Image(image, contentDescription = "The photo as it would be sent", contentScale = ContentScale.Fit, modifier = modifier.fillMaxWidth())
}

/** Full screen, pinch to zoom. */
@Composable
private fun ZoomPhoto(photo: Bitmap, onDismiss: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.scrim) {
            Box {
                Image(
                    remember(photo) { photo.asImageBitmap() },
                    contentDescription = "Photo of the label, large",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, MAX_ZOOM)
                                offset = if (scale == 1f) Offset.Zero else offset + pan
                            }
                        }
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                )
                FilledTonalButton(onDismiss, Modifier.align(Alignment.BottomCenter).padding(24.dp).heightIn(min = 56.dp)) { Text("Close") }
            }
        }
    }
}

private const val MAX_ZOOM = 6f
