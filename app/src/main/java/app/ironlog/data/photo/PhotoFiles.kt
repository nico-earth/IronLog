package app.ironlog.data.photo

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.core.graphics.scale
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Photos of meals and labels. They only pass through: nothing is kept unless the user asks for it. */
@Singleton
class PhotoFiles @Inject constructor(@ApplicationContext private val context: Context) {
    private val capture: File get() = File(File(context.cacheDir, "camera").apply { mkdirs() }, "food.jpg")

    /** Where the camera app writes (overwritten each time, deleted by [forgetCapture]). */
    fun cameraUri(): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", capture)

    fun forgetCapture() {
        capture.delete()
    }

    /** The picture the right way up, at most [longSide] pixels; null if it can't be read. */
    suspend fun load(uri: Uri, longSide: Int): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > longSide) {
                    val f = longSide.toDouble() / longest
                    decoder.setTargetSize((info.size.width * f).roundToInt(), (info.size.height * f).roundToInt())
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrNull()
    }

    /** Puts a copy in the gallery (Pictures/IronLog). */
    suspend fun keep(photo: Bitmap): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "meal-${System.currentTimeMillis()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/IronLog")
            }
            val uri = checkNotNull(context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            checkNotNull(context.contentResolver.openOutputStream(uri)).use { photo.compress(Bitmap.CompressFormat.JPEG, KEEP_QUALITY, it) }
        }.getOrDefault(false)
    }

    companion object {
        /** N12.2: no more than this leaves the phone. */
        const val SEND_LONG_SIDE = 1280

        /** Enough for the fine print of a label without using much memory. */
        const val LABEL_LONG_SIDE = 2600
        private const val SEND_QUALITY = 85
        private const val KEEP_QUALITY = 92

        /**
         * The exact bytes that get sent: scaled down and drawn into a new JPEG, so none of the camera's data (place, time,
         * phone) comes along.
         */
        fun forSending(photo: Bitmap): ByteArray {
            val f = SEND_LONG_SIDE.toDouble() / maxOf(photo.width, photo.height)
            val small = if (f >= 1) photo else photo.scale((photo.width * f).roundToInt(), (photo.height * f).roundToInt())
            return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, SEND_QUALITY, it) }.toByteArray()
        }
    }
}
