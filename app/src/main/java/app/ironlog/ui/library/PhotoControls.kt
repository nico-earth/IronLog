package app.ironlog.ui.library

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.ui.components.ExerciseAnimatedPhoto
import app.ironlog.ui.components.PhotoViewerDialog
import app.ironlog.ui.components.hasExercisePhoto
import app.ironlog.ui.components.rememberPhotoSource

/**
 * Exercise photo with Take / Choose / Remove. The camera writes into [cameraUri] (a FileProvider URI), which [onPicked]
 * then imports.
 */
@Composable
fun PhotoControls(
    info: ExerciseInfo?,
    cameraUri: () -> Uri,
    onPicked: (Uri) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    note: String? = null,
) {
    var viewer by remember { mutableStateOf(false) }
    val source = rememberPhotoSource(cameraUri) { uri, _ -> onPicked(uri) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (info != null && hasExercisePhoto(info)) {
            ExerciseAnimatedPhoto(info, onClick = { viewer = true })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = source.take, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.PhotoCamera, contentDescription = null)
                Spacer(Modifier.size(6.dp))
                Text("Take photo")
            }
            TextButton(onClick = source.choose, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                Spacer(Modifier.size(6.dp))
                Text("Choose")
            }
            if (info?.photoPath != null) {
                TextButton(onClick = onRemove, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Delete, contentDescription = null)
                    Spacer(Modifier.size(6.dp))
                    Text("Remove mine")
                }
            }
        }
        if (source.refused) {
            Text(
                "Allow the camera in the app's system settings to take a photo, or choose one from the gallery.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        val caption = note ?: if (info != null && info.photoPath == null && info.sourceId != null && hasExercisePhoto(info)) {
            "Stock photo: free-exercise-db. Your own photo replaces it."
        } else {
            null
        }
        caption?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
    if (viewer && info != null) PhotoViewerDialog(info, onDismiss = { viewer = false })
}
