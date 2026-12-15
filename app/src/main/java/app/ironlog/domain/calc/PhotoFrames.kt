package app.ironlog.domain.calc

/** One image to show for an exercise: an APK asset or a file in app-private storage. */
sealed interface PhotoFrame {
    val key: String

    data class Asset(val path: String) : PhotoFrame {
        override val key get() = "a:$path"
    }

    data class OwnFile(val name: String) : PhotoFrame {
        override val key get() = "f:$name"
    }
}

/**
 * Which images an exercise shows: the user's own photo (one frame) beats the bundled free-exercise-db
 * pair (start + end position, alternated for a GIF-like loop); nothing when neither exists.
 */
object PhotoFrames {
    const val ASSET_DIR = "exercise_img"
    const val STOCK_FRAMES = 2

    fun of(sourceId: String?, photoPath: String?, stockIds: Set<String>): List<PhotoFrame> = when {
        photoPath != null -> listOf(PhotoFrame.OwnFile(photoPath))
        sourceId != null && sourceId in stockIds -> (0 until STOCK_FRAMES).map { PhotoFrame.Asset("$ASSET_DIR/$sourceId/$it.webp") }
        else -> emptyList()
    }
}
