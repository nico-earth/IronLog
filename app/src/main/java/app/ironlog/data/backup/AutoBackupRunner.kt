package app.ironlog.data.backup

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import dagger.hilt.android.qualifiers.ApplicationContext
import app.ironlog.data.db.BackupDao
import app.ironlog.data.repo.TimeSource
import app.ironlog.domain.calc.BackupRotation
import java.io.FileNotFoundException
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What one auto-backup run did. [Failed.permanent]: retrying won't help (folder gone, access revoked). */
sealed interface AutoBackupOutcome {
    data object Off : AutoBackupOutcome

    data object NothingChanged : AutoBackupOutcome

    data class Written(val file: String, val deleted: Int) : AutoBackupOutcome

    data class Failed(val message: String, val permanent: Boolean) : AutoBackupOutcome
}

/**
 * Writes one backup zip into the user's chosen folder through the Storage Access Framework (no storage
 * permission), then deletes the oldest auto-backups beyond [BackupRotation.KEEP]. Never touches the network.
 */
@Singleton
class AutoBackupRunner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val archive: BackupArchive,
    private val store: AutoBackupStore,
    private val dao: BackupDao,
    private val time: TimeSource,
) {
    private val resolver: ContentResolver get() = context.contentResolver

    /** One run at a time: two workers at once would write two copies of the same data in the same second. */
    private val lock = Mutex()

    /** [force]: back up even if nothing changed since the last backup ("Back up now", debug schedule). */
    suspend fun run(force: Boolean): AutoBackupOutcome = lock.withLock { runLocked(force) }

    private suspend fun runLocked(force: Boolean): AutoBackupOutcome {
        val state = store.current()
        val folder = state.folder ?: return AutoBackupOutcome.Off
        val fingerprint = dao.changeFingerprint()
        if (!force && fingerprint == state.fingerprint) return AutoBackupOutcome.NothingChanged
        val tree = Uri.parse(folder)
        val outcome = try {
            if (!hasAccess(tree)) {
                AutoBackupOutcome.Failed("IronLog no longer has access to the backup folder. Choose the folder again.", permanent = true)
            } else {
                write(tree)
            }
        } catch (e: SecurityException) {
            AutoBackupOutcome.Failed("IronLog no longer has access to the backup folder. Choose the folder again.", permanent = true)
        } catch (e: FileNotFoundException) {
            AutoBackupOutcome.Failed(
                "The backup folder can't be found (deleted or on a removed card). Choose a folder again.",
                permanent = true
            )
        } catch (e: IllegalArgumentException) {
            AutoBackupOutcome.Failed(
                "The backup folder can't be found (deleted or on a removed card). Choose a folder again.",
                permanent = true
            )
        } catch (e: IOException) {
            AutoBackupOutcome.Failed("Writing the backup failed: ${e.message}", permanent = false)
        }
        when (outcome) {
            is AutoBackupOutcome.Written -> store.recordSuccess(time.now(), outcome.file, fingerprint)
            is AutoBackupOutcome.Failed -> store.recordError(time.now(), outcome.message)
            else -> Unit
        }
        return outcome
    }

    /** Records a failure that ran out of retries (the worker's last attempt). */
    suspend fun recordGaveUp(message: String) = store.recordError(time.now(), message)

    private fun hasAccess(tree: Uri): Boolean =
        resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission }

    private suspend fun write(tree: Uri): AutoBackupOutcome {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val name = BackupRotation.fileName(LocalDateTime.ofInstant(Instant.ofEpochMilli(time.now()), time.zone()))
        val doc = withContext(Dispatchers.IO) { DocumentsContract.createDocument(resolver, parent, MIME_ZIP, name) }
            ?: ioError("the folder refused a new file")
        try {
            val out = withContext(Dispatchers.IO) { resolver.openOutputStream(doc, "w") } ?: ioError("can't open the new file")
            archive.write(out)
        } catch (e: Exception) {
            // Never leave a half-written zip that looks like a good backup.
            withContext(Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(resolver, doc) } }
            throw e
        }
        // The provider may rename on a clash ("… (1).zip"): keep the name it really got.
        val written = displayName(doc) ?: name
        return AutoBackupOutcome.Written(written, prune(tree))
    }

    private suspend fun prune(tree: Uri): Int = withContext(Dispatchers.IO) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val docs = mutableMapOf<String, String>()
        resolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null
        )
            ?.use { c -> while (c.moveToNext()) docs[c.getString(1)] = c.getString(0) }
        BackupRotation.toDelete(docs.keys).count { name ->
            runCatching {
                DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, docs.getValue(name)))
            }
                .getOrDefault(false)
        }
    }

    private suspend fun displayName(doc: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            resolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
    }

    private companion object {
        const val MIME_ZIP = "application/zip"

        fun ioError(message: String): Nothing = throw IOException(message)
    }
}
