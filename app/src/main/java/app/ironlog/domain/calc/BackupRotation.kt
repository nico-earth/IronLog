package app.ironlog.domain.calc

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Names and pruning of the automatic backups in the user's folder (SPEC F13.2): `ironlog-backup-YYYY-MM-DD-HHmmss.zip`,
 * newest [KEEP] kept. Only files with this pattern are ever deleted, so manual backups (`…-HHmm.zip`) and anything
 * else in the folder are safe. The name sorts by time, so no file dates are needed.
 */
object BackupRotation {
    const val KEEP = 20
    const val PREFIX = "ironlog-backup-"
    private val FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss")

    /** Seconds in the time tell auto-backups from manual ones (minutes only); " (1)" is a folder app's clash rename. */
    private val AUTO_NAME = Regex("""ironlog-backup-\d{4}-\d{2}-\d{2}-\d{6}( \(\d+\))?\.zip""")

    fun fileName(at: LocalDateTime): String = "$PREFIX${at.format(FORMAT)}.zip"

    fun isAutoBackup(name: String): Boolean = AUTO_NAME.matches(name)

    /** Auto-backup names among [names] beyond the newest [keep], oldest first. */
    fun toDelete(names: Collection<String>, keep: Int = KEEP): List<String> =
        names.filter(::isAutoBackup).distinct().sortedDescending().drop(keep).sorted()
}
