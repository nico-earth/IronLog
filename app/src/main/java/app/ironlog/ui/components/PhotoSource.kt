package app.ironlog.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/** [refused]: the camera permission was turned down, so only [choose] works. */
class PhotoSource(val refused: Boolean, val take: () -> Unit, val choose: () -> Unit)

/**
 * Take a photo with the phone's camera app, or choose one. The Photo Picker needs no permission. The camera app does, since
 * the barcode scanner declares CAMERA: Android then refuses ACTION_IMAGE_CAPTURE until it is granted. The camera writes into
 * [cameraUri] (a FileProvider URI).
 */
@Composable
fun rememberPhotoSource(cameraUri: () -> Uri, onPicked: (uri: Uri, fromCamera: Boolean) -> Unit): PhotoSource {
    val picked by rememberUpdatedState(onPicked)
    var pending by rememberSaveable { mutableStateOf<Uri?>(null) }
    var refused by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { picked(it, false) } }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) pending?.let { picked(it, true) }
        pending = null
    }
    val shoot = {
        val uri = cameraUri()
        pending = uri
        camera.launch(uri)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        refused = !ok
        if (ok) shoot()
    }
    return PhotoSource(
        refused,
        take = {
            val ok = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            if (ok) shoot() else permission.launch(Manifest.permission.CAMERA)
        },
        choose = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
    )
}
