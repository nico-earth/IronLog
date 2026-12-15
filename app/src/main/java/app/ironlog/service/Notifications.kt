package app.ironlog.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import app.ironlog.R

object Notifications {
    const val CHANNEL_REST = "rest_timer"
    const val CHANNEL_REST_DONE = "rest_done"
    const val ID_REST = 1001
    const val ID_REST_DONE = 1002
    const val CHANNEL_RUN = "run_tracking"
    const val CHANNEL_AI = "ai_review"
    const val CHANNEL_WORKOUT = "workout"
    const val ID_RUN = 1003

    fun createChannels(context: Context) {
        createRunChannel(context)
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_AI, context.getString(R.string.channel_ai_review), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.channel_ai_review_desc)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_WORKOUT,
                context.getString(R.string.channel_workout),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.channel_workout_desc)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_REST, context.getString(R.string.channel_rest_timer), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.channel_rest_timer_desc)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_REST_DONE,
                context.getString(R.string.channel_rest_done),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.channel_rest_done_desc)
                setShowBadge(false)
                // The service vibrates/plays sound itself according to Settings; the channel stays silent so the
                // user's in-app toggles are what counts.
                setSound(null, null)
                enableVibration(false)
            },
        )
    }

    fun createRunChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_RUN, context.getString(R.string.channel_run), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.channel_run_desc)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            },
        )
    }

    val alarmAudio: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    fun defaultSoundUri() = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
}
