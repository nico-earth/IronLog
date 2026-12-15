package app.ironlog.data.repo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import app.ironlog.data.db.ExerciseDao
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The user's own exercise photos (camera or Photo Picker). Stored downscaled as JPEG in app-private
 * `filesDir/exercise_photos/`; the row keeps only the file name. Stock photos are assets (see ExercisePhoto.kt).
 * No CAMERA permission: the camera app writes into our FileProvider URI.
 */
@Singleton
class ExercisePhotoRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: ExerciseDao,
    private val time: TimeSource,
) {
    val dir: File get() = File(context.filesDir, DIR).apply { mkdirs() }

    fun file(name: String): File = File(dir, name)

    /** A fresh target for ActivityResultContracts.TakePicture (overwritten each time). */
    fun cameraUri(): Uri {
        val f = File(File(context.cacheDir, CAMERA_DIR).apply { mkdirs() }, "capture.jpg")
        return FileProvider.getUriForFile(context, "${context.packageName}.files", f)
    }

    /** Decodes [uri] (EXIF rotation applied by ImageDecoder), downscales and saves it. False if it can't be read. */
    suspend fun setPhoto(exerciseId: Long, uri: Uri): Boolean {
        val bitmap = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    val longest = max(info.size.width, info.size.height)
                    if (longest > MAX_SIDE_PX) {
                        val f = MAX_SIDE_PX.toDouble() / longest
                        decoder.setTargetSize((info.size.width * f).roundToInt(), (info.size.height * f).roundToInt())
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
        } ?: return false
        return saveBitmap(exerciseId, bitmap)
    }

    /** Writes [bitmap] as the exercise's photo and removes the previous file. */
    suspend fun saveBitmap(exerciseId: Long, bitmap: Bitmap): Boolean = withContext(Dispatchers.IO) {
        val e = dao.getById(exerciseId) ?: return@withContext false
        // A new name each time, so image caches keyed by file name never show the old picture.
        val name = "${e.uuid}-${time.now()}.jpg"
        file(name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
        dao.update(e.copy(photoPath = name, updatedAt = time.now()))
        e.photoPath?.let { old -> if (old != name) file(old).delete() }
        pruneOrphans()
        true
    }

    /**
     * Back to the stock photo (or none). The file stays until the next [pruneOrphans], so the UI can offer
     * Undo via [restorePhoto]. Returns the detached file name.
     */
    suspend fun detachPhoto(exerciseId: Long): String? = withContext(Dispatchers.IO) {
        val e = dao.getById(exerciseId) ?: return@withContext null
        val old = e.photoPath ?: return@withContext null
        dao.update(e.copy(photoPath = null, updatedAt = time.now()))
        old
    }

    suspend fun restorePhoto(exerciseId: Long, name: String) = withContext(Dispatchers.IO) {
        val e = dao.getById(exerciseId) ?: return@withContext
        if (file(name).exists()) dao.update(e.copy(photoPath = name, updatedAt = time.now()))
    }

    /** Deletes photo files no exercise points at any more (after a removal that wasn't undone). */
    suspend fun pruneOrphans(): Int = withContext(Dispatchers.IO) {
        val used = dao.photoPaths().toSet()
        dir.listFiles().orEmpty().filter { it.name !in used }.count { it.delete() }
    }

    companion object {
        const val DIR = "exercise_photos"
        const val CAMERA_DIR = "camera"
        const val MAX_SIDE_PX = 1080
        const val JPEG_QUALITY = 85
    }
}
