package app.ironlog.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.ironlog.domain.model.DistanceUnit
import java.util.Locale

/**
 * Spoken split cues (SPEC F7.12): "1 kilometer. 5 minutes 32 seconds. Average pace 5 minutes 32 per kilometer."
 * Ducks other audio (music keeps playing quieter) and gives focus back when done.
 */
class AudioCues(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
    private var ready = false
    private var pending: String? = null
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        if (ready) {
            configure()
            pending?.let { say(it) }
            pending = null
        }
    }

    private fun configure() {
        tts.language = Locale.getDefault()
        tts.setAudioAttributes(attrs)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                audio.abandonAudioFocusRequest(focus)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                audio.abandonAudioFocusRequest(focus)
            }
        })
    }

    fun speak(cue: SplitCue) {
        val text = text(cue)
        if (ready) say(text) else pending = text
    }

    private fun say(text: String) {
        audio.requestAudioFocus(focus)
        tts.speak(text, TextToSpeech.QUEUE_ADD, null, "split-${System.nanoTime()}")
    }

    fun shutdown() {
        tts.stop()
        tts.shutdown()
        audio.abandonAudioFocusRequest(focus)
    }

    companion object {
        fun text(cue: SplitCue): String {
            val unitWord = if (cue.unit == DistanceUnit.KM) "kilometer" else "mile"
            val distance = "${cue.number} $unitWord${if (cue.number == 1) "" else "s"}"
            val pace = cue.avgPaceSecPerKm?.let { secPerKm ->
                val perUnit = if (cue.unit == DistanceUnit.KM) secPerKm else secPerKm * MILE_KM
                ". Average pace ${minutesSeconds(perUnit.toLong())} per $unitWord"
            }.orEmpty()
            return "$distance. Time ${minutesSeconds(cue.totalSec)}$pace."
        }

        private fun minutesSeconds(sec: Long): String {
            val h = sec / 3600
            val m = sec % 3600 / 60
            val s = sec % 60
            val parts = mutableListOf<String>()
            if (h > 0) parts += "$h hour${if (h == 1L) "" else "s"}"
            if (m > 0 || h > 0) parts += "$m minute${if (m == 1L) "" else "s"}"
            parts += "$s second${if (s == 1L) "" else "s"}"
            return parts.joinToString(" ")
        }

        private const val MILE_KM = 1.609344
    }
}
