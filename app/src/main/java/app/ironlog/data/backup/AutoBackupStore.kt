package app.ironlog.data.backup

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Auto-backup state (SPEC F13.2). Kept out of [app.ironlog.domain.model.AppSettings] on purpose: the folder
 * permission belongs to this phone, so it must not travel inside a backup and be restored on another one.
 */
data class AutoBackupState(
    /** Tree URI from the folder picker, with a persisted read/write permission; null = auto-backup off. */
    val folder: String? = null,
    val folderName: String? = null,
    val lastAt: Long? = null,
    val lastFile: String? = null,
    val lastError: String? = null,
    val lastErrorAt: Long? = null,
    /** Data fingerprint at the last successful backup ([app.ironlog.data.db.BackupDao.changeFingerprint]). */
    val fingerprint: String? = null,
    /** Debug builds only: back up every 15 minutes, changed or not, to check rotation. */
    val debugEvery15Min: Boolean = false,
) {
    val enabled: Boolean get() = folder != null
}

@Singleton
class AutoBackupStore @Inject constructor(private val dataStore: DataStore<Preferences>) {
    private object Keys {
        val FOLDER = stringPreferencesKey("autoBackupFolder")
        val FOLDER_NAME = stringPreferencesKey("autoBackupFolderName")
        val LAST_AT = longPreferencesKey("autoBackupLastAt")
        val LAST_FILE = stringPreferencesKey("autoBackupLastFile")
        val LAST_ERROR = stringPreferencesKey("autoBackupLastError")
        val LAST_ERROR_AT = longPreferencesKey("autoBackupLastErrorAt")
        val FINGERPRINT = stringPreferencesKey("autoBackupFingerprint")
        val DEBUG_15 = booleanPreferencesKey("autoBackupDebug15")
    }

    val state: Flow<AutoBackupState> = dataStore.data.map { p ->
        AutoBackupState(
            folder = p[Keys.FOLDER],
            folderName = p[Keys.FOLDER_NAME],
            lastAt = p[Keys.LAST_AT],
            lastFile = p[Keys.LAST_FILE],
            lastError = p[Keys.LAST_ERROR],
            lastErrorAt = p[Keys.LAST_ERROR_AT],
            fingerprint = p[Keys.FINGERPRINT],
            debugEvery15Min = p[Keys.DEBUG_15] ?: false,
        )
    }

    suspend fun current(): AutoBackupState = state.first()

    suspend fun setFolder(uri: String?, name: String?) = dataStore.edit { p ->
        if (uri == null) p.remove(Keys.FOLDER) else p[Keys.FOLDER] = uri
        if (name == null) p.remove(Keys.FOLDER_NAME) else p[Keys.FOLDER_NAME] = name
        // A new folder starts clean: back up on the next run even if nothing changed.
        p.remove(Keys.FINGERPRINT)
        p.remove(Keys.LAST_ERROR)
        p.remove(Keys.LAST_ERROR_AT)
    }

    suspend fun recordSuccess(at: Long, file: String, fingerprint: String) = dataStore.edit { p ->
        p[Keys.LAST_AT] = at
        p[Keys.LAST_FILE] = file
        p[Keys.FINGERPRINT] = fingerprint
        p.remove(Keys.LAST_ERROR)
        p.remove(Keys.LAST_ERROR_AT)
    }

    suspend fun recordError(at: Long, message: String) = dataStore.edit { p ->
        p[Keys.LAST_ERROR] = message
        p[Keys.LAST_ERROR_AT] = at
    }

    suspend fun setDebugEvery15Min(on: Boolean) = dataStore.edit { it[Keys.DEBUG_15] = on }
}
