package app.ironlog.ui.workout

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.provider.Settings
import android.widget.ImageView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.ironlog.domain.calc.Compliment
import app.ironlog.domain.calc.SeasonItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** End-of-workout cheer with the season's equivalent of the weight lifted, next to the month's picture. */
@Composable
fun ComplimentCard(c: Compliment) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            SeasonPicture(c.item, Modifier.size(96.dp))
            Spacer(Modifier.size(16.dp))
            Column {
                Text(c.cheer, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                c.equivalent?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            }
        }
    }
}

/**
 * The month's animated GIF from assets (`assets/compliment/<month>.gif`) when it exists, else its emoji. GIFs
 * play with the platform decoder (API 28+, no library) and stay on the first frame when animations are off.
 */
@Composable
private fun SeasonPicture(item: SeasonItem, modifier: Modifier) {
    val context = LocalContext.current
    val gif by produceState<Drawable?>(null, item.gif) { value = withContext(Dispatchers.IO) { loadGif(context, item.gif) } }
    val drawable = gif
    Box(modifier.semantics { contentDescription = item.singular }, contentAlignment = Alignment.Center) {
        if (drawable != null) {
            AndroidView(
                factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
                update = { view ->
                    view.setImageDrawable(drawable)
                    if (drawable is AnimatedImageDrawable && animationsOn(view.context)) drawable.start()
                },
                modifier = Modifier.size(96.dp),
            )
        } else {
            Text(item.emoji, fontSize = 64.sp)
        }
    }
}

private fun loadGif(context: Context, path: String): Drawable? {
    val folder = path.substringBeforeLast('/')
    val name = path.substringAfterLast('/')
    if (runCatching { context.assets.list(folder)?.contains(name) }.getOrNull() != true) return null
    return runCatching {
        ImageDecoder.decodeDrawable(ImageDecoder.createSource(context.assets, path)).also {
            if (it is AnimatedImageDrawable) it.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
        }
    }.getOrNull()
}

private fun animationsOn(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
