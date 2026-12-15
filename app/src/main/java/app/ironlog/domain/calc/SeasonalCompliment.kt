package app.ironlog.domain.calc

import java.time.Instant
import java.time.Month
import java.time.ZoneId
import kotlin.math.roundToInt

/** One month's "you lifted N of these" item. Weights are in lb. */
data class SeasonItem(
    val month: Month,
    val singular: String,
    val plural: String,
    /** "a" or "an", for "60% of an Adult Reindeer". */
    val article: String,
    val unitLb: Double,
    /** Shown until the month's GIF exists in assets/[gif]. */
    val emoji: String,
    /** Asset path of the month's animated GIF, e.g. "compliment/november.gif" (may be missing). */
    val gif: String,
)

/** The end-of-workout compliment: a cheer and, when there was volume, the season's equivalent. */
data class Compliment(val cheer: String, val equivalent: String?, val item: SeasonItem)

/**
 * End-of-workout compliment: total weight lifted as a seasonal item, e.g. in November
 * "You lifted about 31 Thanksgiving Turkeys." The month is the workout's own, in its time zone.
 */
object SeasonalCompliment {
    private fun item(m: Month, singular: String, plural: String, article: String, lb: Double, emoji: String) =
        SeasonItem(m, singular, plural, article, lb, emoji, "compliment/${m.name.lowercase()}.gif")

    val ITEMS: List<SeasonItem> = listOf(
        item(Month.JANUARY, "Adult Male Polar Bear", "Adult Male Polar Bears", "an", 1000.0, "🐻‍❄️"),
        item(Month.FEBRUARY, "Wooden Sleigh", "Wooden Sleighs", "a", 500.0, "🛷"),
        // No pot-of-gold emoji: a gold coin is closest.
        item(Month.MARCH, "Pot of Gold", "Pots of Gold", "a", 50.0, "🪙"),
        item(Month.APRIL, "Flemish Giant Rabbit", "Flemish Giant Rabbits", "a", 20.0, "🐇"),
        item(Month.MAY, "Thoroughbred Racehorse", "Thoroughbred Racehorses", "a", 1000.0, "🐎"),
        item(Month.JUNE, "Tiered Wedding Cake", "Tiered Wedding Cakes", "a", 100.0, "🎂"),
        // No surfboard emoji: the surfer is closest.
        item(Month.JULY, "Surfboard", "Surfboards", "a", 10.0, "🏄"),
        item(Month.AUGUST, "State Fair Prize Hog", "State Fair Prize Hogs", "a", 500.0, "🐖"),
        item(Month.SEPTEMBER, "Bushel of Apples", "Bushels of Apples", "a", 40.0, "🍎"),
        item(Month.OCTOBER, "Carving Pumpkin", "Carving Pumpkins", "a", 25.0, "🎃"),
        item(Month.NOVEMBER, "Thanksgiving Turkey", "Thanksgiving Turkeys", "a", 20.0, "🦃"),
        item(Month.DECEMBER, "Adult Reindeer", "Adult Reindeer", "an", 250.0, "🦌"),
    )

    val CHEERS = listOf(
        "Great work!",
        "Strong session!",
        "Nicely done!",
        "That's how it's done!",
        "Solid work today!",
        "Beast mode!",
    )

    private const val WHOLE_FROM = 10.0
    private const val MIN_SHARE = 0.1
    private const val PERCENT = 100
    private const val PERCENT_STEP = 10

    fun itemFor(month: Month): SeasonItem = ITEMS.first { it.month == month }

    fun monthOf(epochMs: Long, zoneId: String): Month =
        Instant.ofEpochMilli(epochMs).atZone(runCatching { ZoneId.of(zoneId) }.getOrDefault(ZoneId.of("UTC"))).month

    /** [seed] (the session id) picks the cheer, so the same workout always gets the same one. */
    fun build(volumeKg: Double, startedAt: Long, zoneId: String, seed: Long): Compliment {
        val item = itemFor(monthOf(startedAt, zoneId))
        val cheer = CHEERS[Math.floorMod(seed, CHEERS.size.toLong()).toInt()]
        return Compliment(cheer, equivalent(volumeKg / Units.KG_PER_LB, item), item)
    }

    /**
     * "You lifted about 31 Thanksgiving Turkeys." (≥ 10: whole number), "about 2.5 Adult Reindeer" (1–10: one
     * decimal), "about 60% of an Adult Male Polar Bear" (below 1, to the nearest 10%), or null when it's under 10%.
     */
    fun equivalent(volumeLb: Double, item: SeasonItem): String? {
        val n = volumeLb / item.unitLb
        return when {
            n.isNaN() || n < MIN_SHARE -> null
            n >= WHOLE_FROM -> "You lifted about ${n.roundToInt()} ${item.plural}."
            n >= 1.0 -> {
                val oneDecimal = (n * PERCENT_STEP).roundToInt() / PERCENT_STEP.toDouble()
                val text = if (oneDecimal % 1.0 == 0.0) oneDecimal.toInt().toString() else oneDecimal.toString()
                "You lifted about $text ${if (oneDecimal == 1.0) item.singular else item.plural}."
            }
            else -> {
                val pct = (n * PERCENT / PERCENT_STEP).roundToInt() * PERCENT_STEP
                if (pct >= PERCENT) {
                    "You lifted almost ${item.article} ${item.singular}."
                } else {
                    "You lifted about $pct% of ${item.article} ${item.singular}."
                }
            }
        }
    }
}
