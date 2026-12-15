package app.ironlog.data.backup

/**
 * Asks for an automatic backup soon (SPEC F13.2): called after a workout, a cardio entry or a run is finished.
 * The real one is WorkManager based ([app.ironlog.service.AutoBackupWorker]); tests use [None].
 */
fun interface AutoBackupScheduler {
    fun dataChanged()

    companion object {
        val None = AutoBackupScheduler {}
    }
}
