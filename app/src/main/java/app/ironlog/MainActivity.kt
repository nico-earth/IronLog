package app.ironlog

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.model.AppSettings
import app.ironlog.ui.IronLogRoot
import app.ironlog.ui.theme.IronLogTheme
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var settingsRepository: SettingsRepository

    @Inject lateinit var launchRequests: LaunchRequests

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handle(intent)
        enableEdgeToEdge()
        setContent {
            val settings by settingsRepository.settings.collectAsStateWithLifecycle(initialValue = null as AppSettings?)
            IronLogTheme(themeMode = settings?.themeMode ?: AppSettings().themeMode) {
                IronLogRoot()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** Run notification taps (F7.2): open the live run, and for Stop ask to finish there. Widget: start next (M5). */
    private fun handle(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_RUN, false) == true) {
            launchRequests.openRun(stop = intent.getBooleanExtra(EXTRA_STOP_RUN, false))
        }
        if (intent?.getBooleanExtra(EXTRA_START_NEXT, false) == true) {
            intent.removeExtra(EXTRA_START_NEXT)
            launchRequests.startNext()
        }
        sharedFood(intent)?.let { launchRequests.openFood(it.toString()) }
    }

    /** A recipe or template from another app (N11.2). Only content:// : a file:// path could name this app's own files. */
    private fun sharedFood(intent: Intent?): Uri? {
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        val uri = when (intent.action) {
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            Intent.ACTION_VIEW -> intent.data
            else -> null
        }
        return uri?.takeIf { it.scheme == "content" }
    }

    companion object {
        const val EXTRA_OPEN_RUN = "app.ironlog.OPEN_RUN"
        const val EXTRA_STOP_RUN = "app.ironlog.STOP_RUN"
        const val EXTRA_START_NEXT = "app.ironlog.START_NEXT"
    }
}

/** One-shot navigation requests from intents (notification taps) to the Compose nav graph. */
@javax.inject.Singleton
class LaunchRequests @Inject constructor() {
    data class OpenRun(val stop: Boolean, val nonce: Long = System.nanoTime())

    private val _openRun = kotlinx.coroutines.flow.MutableStateFlow<OpenRun?>(null)
    val openRun: kotlinx.coroutines.flow.StateFlow<OpenRun?> = _openRun

    fun openRun(stop: Boolean) {
        _openRun.value = OpenRun(stop)
    }

    fun consumed() {
        _openRun.value = null
    }

    /** Home widget's Start button (M5); the nonce makes two taps two requests. */
    private val _startNext = kotlinx.coroutines.flow.MutableStateFlow<Long?>(null)
    val startNext: kotlinx.coroutines.flow.StateFlow<Long?> = _startNext

    fun startNext() {
        _startNext.value = System.nanoTime()
    }

    fun startNextConsumed() {
        _startNext.value = null
    }

    /** Uri of a recipe or template file to look at (N11.2). */
    private val _openFood = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val openFood: kotlinx.coroutines.flow.StateFlow<String?> = _openFood

    fun openFood(uri: String) {
        _openFood.value = uri
    }

    fun openFoodConsumed() {
        _openFood.value = null
    }
}
