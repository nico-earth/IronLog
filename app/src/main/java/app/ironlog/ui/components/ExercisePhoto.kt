package app.ironlog.ui.components

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import app.ironlog.data.repo.ExercisePhotoRepository
import app.ironlog.domain.calc.PhotoFrame
import app.ironlog.domain.calc.PhotoFrames
import app.ironlog.domain.model.ExerciseInfo
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Decodes exercise photos off the main thread with a small memory cache (no image library needed). */
@Singleton
class ExerciseImageLoader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val photos: ExercisePhotoRepository,
) {
    /** sourceIds that have bundled photos: one asset listing, then a set lookup per exercise. */
    val stockIds: Set<String> by lazy { context.assets.list(PhotoFrames.ASSET_DIR).orEmpty().toSet() }

    private val cache = object : LruCache<String, ImageBitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * BYTES_PER_PIXEL
    }

    fun frames(info: ExerciseInfo?): List<PhotoFrame> =
        if (info == null) emptyList() else PhotoFrames.of(info.sourceId, info.photoPath, stockIds)

    fun cached(frame: PhotoFrame, maxPx: Int): ImageBitmap? = cache.get("${frame.key}@$maxPx")

    /** [maxPx]: longest side wanted; decoding subsamples by powers of two to stay above it. */
    suspend fun load(frame: PhotoFrame, maxPx: Int): ImageBitmap? {
        val key = "${frame.key}@$maxPx"
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                open(frame).use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                open(frame).use { BitmapFactory.decodeStream(it, null, opts) }?.asImageBitmap()
            }.getOrNull()?.also { cache.put(key, it) }
        }
    }

    private fun open(frame: PhotoFrame): InputStream = when (frame) {
        is PhotoFrame.Asset -> context.assets.open(frame.path)
        is PhotoFrame.OwnFile -> photos.file(frame.name).inputStream()
    }

    private companion object {
        const val CACHE_BYTES = 16 * 1024 * 1024
        const val BYTES_PER_PIXEL = 4
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ImageLoaderEntryPoint {
    fun imageLoader(): ExerciseImageLoader
}

@Composable
fun rememberExerciseImageLoader(): ExerciseImageLoader {
    val context = LocalContext.current.applicationContext
    return remember(context) { EntryPointAccessors.fromApplication(context, ImageLoaderEntryPoint::class.java).imageLoader() }
}

@Composable
private fun rememberFrame(frame: PhotoFrame?, maxPx: Int): ImageBitmap? {
    val loader = rememberExerciseImageLoader()
    val bitmap by produceState(frame?.let { loader.cached(it, maxPx) }, frame, maxPx) {
        value = frame?.let { loader.load(it, maxPx) }
    }
    return bitmap
}

private val ThumbShape = RoundedCornerShape(8.dp)
private const val THUMB_PX = 160
private const val LARGE_PX = 800
private const val FRAME_MS = 800L
private const val PHOTO_RATIO = 3f / 2f

/** Small static thumbnail (first frame); a neutral icon when the exercise has no photo. */
@Composable
fun ExerciseThumb(info: ExerciseInfo?, modifier: Modifier = Modifier, size: Dp = 48.dp, onClick: (() -> Unit)? = null) {
    val loader = rememberExerciseImageLoader()
    val frame = remember(info?.sourceId, info?.photoPath) { loader.frames(info).firstOrNull() }
    val bitmap = rememberFrame(frame, THUMB_PX)
    Box(
        modifier.size(size).clip(ThumbShape).background(MaterialTheme.colorScheme.surfaceVariant)
            .then(if (onClick != null && frame != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap,
                contentDescription = info?.name?.let {
                    "Photo of $it"
                },
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                info?.let {
                    equipmentIcon(it.equipment)
                } ?: Icons.Default.FitnessCenter,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Large photo; the stock start/end pair alternates every 0.8 s while the screen is visible. */
@Composable
fun ExerciseAnimatedPhoto(info: ExerciseInfo?, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val loader = rememberExerciseImageLoader()
    val frames = remember(info?.sourceId, info?.photoPath) { loader.frames(info) }
    if (frames.isEmpty()) return
    var index by remember(frames) { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    if (frames.size > 1) {
        LaunchedEffect(frames, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(FRAME_MS)
                    index = (index + 1) % frames.size
                }
            }
        }
    }
    // Load every frame up front so flipping never flashes an empty box.
    val bitmaps = frames.map { rememberFrame(it, LARGE_PX) }
    val shown = bitmaps[index] ?: bitmaps.firstOrNull { it != null }
    // Stock photos are shot on white, so white bars blend in; own photos letterbox on black.
    val backdrop = if (frames.first() is PhotoFrame.Asset) Color.White else Color.Black
    Box(
        modifier.fillMaxWidth().aspectRatio(PHOTO_RATIO).clip(ThumbShape).background(backdrop)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        shown?.let {
            Image(
                it,
                contentDescription = info?.name?.let { n ->
                    "Photo of $n"
                },
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/** Full-screen view; tap anywhere to close. */
@Composable
fun PhotoViewerDialog(info: ExerciseInfo, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black).clickable(onClick = onDismiss), contentAlignment = Alignment.Center) {
            ExerciseAnimatedPhoto(info)
        }
    }
}

/** True when [info] has something to show (own or stock photo). */
@Composable
fun hasExercisePhoto(info: ExerciseInfo?): Boolean {
    val loader = rememberExerciseImageLoader()
    return remember(info?.sourceId, info?.photoPath) { loader.frames(info).isNotEmpty() }
}
