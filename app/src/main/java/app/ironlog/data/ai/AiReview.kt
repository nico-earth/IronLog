package app.ironlog.data.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import java.time.DayOfWeek
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Where the user's Anthropic API key lives. The real one encrypts it with the Android Keystore; tests use memory. */
interface ApiKeyStore {
    val hasKey: StateFlow<Boolean>

    fun get(): String?

    fun set(key: String?)
}

/**
 * The API key, encrypted with an AES-GCM key that never leaves the Android Keystore. The ciphertext sits in a
 * private SharedPreferences file, which Auto Backup doesn't include (the backup rules only list the database and
 * DataStore), and IronLog's own backups never contain it. Uninstalling the app or clearing its data loses it.
 */
@Singleton
class KeystoreApiKeyStore @Inject constructor(@ApplicationContext context: Context) : ApiKeyStore {
    private val prefs = context.getSharedPreferences("ai_secret", Context.MODE_PRIVATE)
    private val _hasKey = MutableStateFlow(prefs.contains(PREF))
    override val hasKey: StateFlow<Boolean> = _hasKey.asStateFlow()

    override fun get(): String? {
        val stored = prefs.getString(PREF, null) ?: return null
        return runCatching {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
        }.getOrNull()
    }

    override fun set(key: String?) {
        if (key.isNullOrBlank()) {
            prefs.edit().remove(PREF).apply()
            _hasKey.value = false
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val out = cipher.iv + cipher.doFinal(key.trim().toByteArray(Charsets.UTF_8))
        prefs.edit().putString(PREF, Base64.encodeToString(out, Base64.NO_WRAP)).apply()
        _hasKey.value = true
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BITS)
                .build(),
        )
        return gen.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "ironlog_ai_api_key"
        const val PREF = "anthropic_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val KEY_BITS = 256
    }
}

/** AI weekly review settings and status (this phone only, like auto-backup). Off by default. */
data class AiState(
    val enabled: Boolean = false,
    val day: DayOfWeek = DayOfWeek.MONDAY,
    val lastError: String? = null,
    val lastErrorAt: Long? = null,
    val lastRunAt: Long? = null,
    /** "Estimate from photo" and "Ask Claude" for labels (N12). Also needs a key. */
    val photos: Boolean = false,
    val photoModel: String = AnthropicPhotoClient.DEFAULT_MODEL,
)

@Singleton
class AiStore @Inject constructor(private val dataStore: DataStore<Preferences>) {
    private object Keys {
        val ENABLED = booleanPreferencesKey("aiEnabled")
        val DAY = stringPreferencesKey("aiDay")
        val LAST_ERROR = stringPreferencesKey("aiLastError")
        val LAST_ERROR_AT = longPreferencesKey("aiLastErrorAt")
        val LAST_RUN_AT = longPreferencesKey("aiLastRunAt")
        val PHOTOS = booleanPreferencesKey("aiPhotos")
        val PHOTO_MODEL = stringPreferencesKey("aiPhotoModel")
    }

    val state: Flow<AiState> = dataStore.data.map { p ->
        AiState(
            enabled = p[Keys.ENABLED] ?: false,
            day = p[Keys.DAY]?.let { runCatching { DayOfWeek.valueOf(it) }.getOrNull() } ?: DayOfWeek.MONDAY,
            lastError = p[Keys.LAST_ERROR],
            lastErrorAt = p[Keys.LAST_ERROR_AT],
            lastRunAt = p[Keys.LAST_RUN_AT],
            photos = p[Keys.PHOTOS] ?: false,
            photoModel = p[Keys.PHOTO_MODEL] ?: AnthropicPhotoClient.DEFAULT_MODEL,
        )
    }

    suspend fun current(): AiState = state.first()

    suspend fun setEnabled(on: Boolean) = dataStore.edit { it[Keys.ENABLED] = on }

    suspend fun setDay(day: DayOfWeek) = dataStore.edit { it[Keys.DAY] = day.name }

    suspend fun setPhotos(on: Boolean) = dataStore.edit { it[Keys.PHOTOS] = on }

    /** Blank goes back to the default model. */
    suspend fun setPhotoModel(id: String) = dataStore.edit { p ->
        val m = id.trim()
        if (m.isEmpty() || m == AnthropicPhotoClient.DEFAULT_MODEL) p.remove(Keys.PHOTO_MODEL) else p[Keys.PHOTO_MODEL] = m
    }

    suspend fun recordError(at: Long, message: String) = dataStore.edit { p ->
        p[Keys.LAST_ERROR] = message
        p[Keys.LAST_ERROR_AT] = at
    }

    suspend fun recordSuccess(at: Long) = dataStore.edit { p ->
        p[Keys.LAST_RUN_AT] = at
        p.remove(Keys.LAST_ERROR)
        p.remove(Keys.LAST_ERROR_AT)
    }
}
