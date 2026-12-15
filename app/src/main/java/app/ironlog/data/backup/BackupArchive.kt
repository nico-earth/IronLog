package app.ironlog.data.backup

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import app.ironlog.data.db.BackupDao
import app.ironlog.data.repo.ExercisePhotoRepository
import java.io.BufferedInputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A backup read from a file, waiting for Merge / Replace all. [photos] is a staging folder (zip backups only). */
class RestoreBundle(val file: BackupFile, internal val photos: File?) {
    val photoCount: Int get() = photos?.listFiles()?.size ?: 0
}

/**
 * The backup file (SPEC F13.1, F13.2): a zip with `backup.json` (format version 2) and `photos/<file>` for the
 * user's own exercise photos. Written as a stream, so a 12-year history never has to fit in memory as text.
 * Reading also accepts a bare .json backup (version 1 or 2), recognised by content, not by file name.
 */
@Singleton
class BackupArchive @Inject constructor(
    @ApplicationContext private val context: Context,
    private val backup: BackupRepository,
    private val photos: ExercisePhotoRepository,
    private val dao: BackupDao,
) {
    /** Writes the whole backup to [out] (closed afterwards). Returns the number of photos included. */
    suspend fun write(out: OutputStream): Int {
        val file = backup.export()
        return withContext(Dispatchers.IO) {
            var count = 0
            ZipOutputStream(out.buffered()).use { zip ->
                zip.putNextEntry(ZipEntry(JSON_ENTRY))
                backup.writeJson(file, NonClosing(zip))
                zip.closeEntry()
                for (name in file.exercises.mapNotNull { it.photo }.filter(::isSafeName).distinct()) {
                    val f = photos.file(name)
                    if (!f.isFile) continue
                    zip.putNextEntry(ZipEntry(PHOTO_DIR + name))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                    count++
                }
            }
            count
        }
    }

    /** A copy of the current data in app storage before an import ("pre-import", "pre-jefit-import"); keeps the newest few. */
    suspend fun writeSafetyCopy(prefix: String): File {
        val dir = File(context.filesDir, SAFETY_DIR).apply { mkdirs() }
        val f = File(dir, "$prefix-${System.currentTimeMillis()}.zip")
        try {
            write(f.outputStream())
        } catch (e: Exception) {
            f.delete()
            throw e
        }
        withContext(Dispatchers.IO) {
            dir.listFiles().orEmpty().filter { it.name.startsWith("$prefix-") }
                .sortedByDescending { it.lastModified() }.drop(SAFETY_KEEP).forEach { it.delete() }
        }
        return f
    }

    /** Reads a zip or bare .json backup from [input] (closed afterwards). Throws [BackupFormatException]. */
    suspend fun read(input: InputStream): RestoreBundle = withContext(Dispatchers.IO) {
        BufferedInputStream(input).use { buffered ->
            buffered.mark(2)
            val zipped = buffered.read() == 'P'.code && buffered.read() == 'K'.code
            buffered.reset()
            if (zipped) readZip(buffered) else RestoreBundle(backup.parse(buffered), null)
        }
    }

    private fun readZip(input: InputStream): RestoreBundle {
        val staging = File(context.cacheDir, STAGING_DIR).apply {
            deleteRecursively()
            mkdirs()
        }
        var file: BackupFile? = null
        try {
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    when {
                        entry.isDirectory -> Unit
                        name == JSON_ENTRY -> file = backup.parse(NonClosingInput(zip))
                        // Only plain file names directly under photos/: no "..", no sub-folders, no absolute paths.
                        name.startsWith(PHOTO_DIR) && isSafeName(name.removePrefix(PHOTO_DIR)) ->
                            File(staging, name.removePrefix(PHOTO_DIR)).outputStream().use { zip.copyTo(it) }
                        else -> Unit // unknown entries are ignored
                    }
                }
            }
        } catch (e: BackupFormatException) {
            throw e
        } catch (e: Exception) {
            formatError("Not a readable zip: ${e.message}")
        }
        return RestoreBundle(file ?: formatError("The zip has no $JSON_ENTRY"), staging)
    }

    /** Imports [bundle]: photos first (unique file names, so nothing is overwritten), then the data, then tidy up. */
    suspend fun import(bundle: RestoreBundle, mode: ImportMode): ImportReport {
        withContext(Dispatchers.IO) {
            bundle.photos?.listFiles()?.forEach { f ->
                val target = photos.file(f.name)
                if (!target.exists()) f.copyTo(target)
            }
        }
        val report = backup.import(bundle.file, mode)
        withContext(Dispatchers.IO) {
            for (name in bundle.file.exercises.mapNotNull { it.photo }.distinct()) {
                if (!photos.file(name).isFile) dao.clearPhotoPath(name)
            }
            bundle.photos?.deleteRecursively()
        }
        photos.pruneOrphans()
        return report
    }

    /** ZipOutputStream must stay open after the JSON encoder is done with its entry. */
    private class NonClosing(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

        override fun close() = flush()
    }

    private class NonClosingInput(private val input: InputStream) : InputStream() {
        override fun read(): Int = input.read()

        override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len)

        override fun close() = Unit
    }

    companion object {
        const val JSON_ENTRY = "backup.json"
        const val PHOTO_DIR = "photos/"
        const val SAFETY_DIR = "backups"
        const val SAFETY_KEEP = 3
        private const val STAGING_DIR = "restore"
        private val SAFE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")

        private fun formatError(message: String): Nothing = throw BackupFormatException(message)

        /** A photo file name we are willing to write: no path separators, no "..". */
        fun isSafeName(name: String): Boolean = SAFE_NAME.matches(name) && ".." !in name
    }
}
