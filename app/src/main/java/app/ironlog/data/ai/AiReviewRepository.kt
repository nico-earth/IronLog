package app.ironlog.data.ai

import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import app.ironlog.data.db.AiReviewDao
import app.ironlog.data.db.AiReviewEntity
import app.ironlog.data.db.BodyMetricDao
import app.ironlog.data.db.GpsDao
import app.ironlog.data.db.HealthDao
import app.ironlog.data.db.ProgressDao
import app.ironlog.data.repo.ExerciseRepository
import app.ironlog.data.repo.SettingsRepository
import app.ironlog.data.repo.TimeSource
import app.ironlog.data.repo.localDateOf
import app.ironlog.data.repo.toLogged
import app.ironlog.domain.calc.BestEfforts
import app.ironlog.domain.calc.DatedSet
import app.ironlog.domain.calc.DatedValue
import app.ironlog.domain.calc.Digest
import app.ironlog.domain.calc.DigestExerciseInfo
import app.ironlog.domain.calc.DigestInput
import app.ironlog.domain.calc.DigestRun
import app.ironlog.domain.calc.DigestSession
import app.ironlog.domain.calc.Effort
import app.ironlog.domain.calc.RunEffort
import app.ironlog.domain.calc.RunningPrs
import app.ironlog.domain.calc.Units
import app.ironlog.domain.calc.WeeklyDigest
import app.ironlog.domain.model.ActivityType
import app.ironlog.domain.model.BodyMetricType
import app.ironlog.domain.model.SessionKind
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/** What came back from Claude. */
sealed interface AiReply {
    data class Text(val text: String, val model: String) : AiReply

    /** The key was rejected (401/403): retrying won't help. */
    data class BadKey(val message: String) : AiReply

    /** Network trouble, rate limit, overload: worth retrying later. */
    data class Transient(val message: String) : AiReply

    /** Anything else, refusals included: shown to the user, not retried. */
    data class Failed(val message: String) : AiReply
}

/** The network call of the weekly review. Behind an interface so tests never touch the network. */
fun interface AiClient {
    suspend fun review(apiKey: String, system: String, user: String): AiReply
}

/**
 * Claude API through the official Java SDK with the user's own key. Opus 5.5 at low effort: a short review of a
 * few kilobytes of JSON, roughly cents a week. Thinking is always on for this model, so [MAX_TOKENS] leaves room
 * for it as well as the ~200-word answer.
 */
@Singleton
class AnthropicAiClient @Inject constructor() : AiClient {
    override suspend fun review(apiKey: String, system: String, user: String): AiReply {
        val params = MessageCreateParams.builder()
            .model(MODEL)
            .maxTokens(MAX_TOKENS)
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
            .system(system)
            .addUserMessage(user)
            .build()
        return askClaude(apiKey, "review", "Will try again later.", params)
    }

    companion object {
        const val MODEL = "claude-opus-5-5"
        const val MAX_TOKENS = 4_000L
    }
}

sealed interface AiOutcome {
    data class Saved(val review: AiReviewEntity) : AiOutcome

    data object NoKey : AiOutcome

    data object NoData : AiOutcome

    data class Error(val message: String, val retry: Boolean) : AiOutcome
}

/**
 * AI weekly review (M5 block 5): builds the week's [Digest] from the database, sends it with a fixed coaching
 * prompt, stores the answer. Opt-in, the user's own key, aggregated stats only (see [WeeklyDigest]).
 */
@Singleton
class AiReviewRepository @Inject constructor(
    private val dao: AiReviewDao,
    private val progressDao: ProgressDao,
    private val healthDao: HealthDao,
    private val gps: GpsDao,
    private val bodyDao: BodyMetricDao,
    private val exercises: ExerciseRepository,
    private val settings: SettingsRepository,
    private val keys: ApiKeyStore,
    private val store: AiStore,
    private val client: AiClient,
    private val time: TimeSource,
) {
    val reviews: Flow<List<AiReviewEntity>> = dao.observeAll()

    fun today(): LocalDate = java.time.Instant.ofEpochMilli(time.now()).atZone(time.zone()).toLocalDate()

    suspend fun lastWeekStart(): LocalDate = WeeklyDigest.lastWeekStart(today(), settings.current().firstDayOfWeek)

    /** The exact JSON that would be sent for [weekStart], or null when that week has no workouts or runs. */
    suspend fun preview(weekStart: LocalDate): String? = input(weekStart).takeIf(WeeklyDigest::hasData)
        ?.let { WeeklyDigest.toJson(WeeklyDigest.build(it)) }

    suspend fun delete(id: Long) = dao.delete(id)

    /** Undo of [delete]. */
    suspend fun restore(review: AiReviewEntity) = dao.insert(review)

    /** Writes the review for [weekStart] (replacing an older one for that week). */
    suspend fun generate(weekStart: LocalDate): AiOutcome {
        val key = keys.get() ?: return AiOutcome.NoKey
        val input = input(weekStart)
        if (!WeeklyDigest.hasData(input)) return AiOutcome.NoData
        val json = WeeklyDigest.toJson(WeeklyDigest.build(input))
        return when (val reply = client.review(key, SYSTEM_PROMPT, "Here is my training week as JSON:\n\n$json")) {
            is AiReply.Text -> {
                val review =
                    AiReviewEntity(weekStart = weekStart.toEpochDay(), createdAt = time.now(), model = reply.model, text = reply.text)
                val id = dao.insert(review)
                store.recordSuccess(time.now())
                AiOutcome.Saved(review.copy(id = id))
            }
            is AiReply.BadKey -> fail(reply.message, retry = false)
            is AiReply.Transient -> fail(reply.message, retry = true)
            is AiReply.Failed -> fail(reply.message, retry = false)
        }
    }

    /** Scheduled run: last week's review, once, from the chosen day on. */
    suspend fun runIfDue(): AiOutcome? {
        val state = store.current()
        if (!state.enabled || !keys.hasKey.value) return null
        val s = settings.current()
        if (!WeeklyDigest.isDue(today(), state.day, s.firstDayOfWeek)) return null
        val week = lastWeekStart()
        if (dao.forWeek(week.toEpochDay()) != null) return null
        return generate(week)
    }

    private suspend fun fail(message: String, retry: Boolean): AiOutcome {
        store.recordError(time.now(), message)
        return AiOutcome.Error(message, retry)
    }

    private suspend fun input(weekStart: LocalDate): DigestInput {
        val s = settings.current()
        val end = weekStart.plusDays(7)
        val sets = progressDao.observeCompletedSets().first()
            .map { DatedSet(it.toLogged(), localDateOf(it.startedAt, it.zoneId)) }
            .filter { it.date.isBefore(end) }
        val infos = exercises.exercises.first().associate { it.id to DigestExerciseInfo(it.name, it.primaryMuscles, it.secondaryMuscles) }
        val sessions = healthDao.sessions().map { r ->
            val minutes = r.endedAt?.takeIf { it > r.startedAt }?.let { ((it - r.startedAt) / MS_PER_MIN).toInt() }
                ?: r.durationSec?.let { (it / SEC_PER_MIN).toInt() }
            DigestSession(r.id, localDateOf(r.startedAt, r.zoneId), r.name, minutes, r.kind == SessionKind.CARDIO.name)
        }
        val activities = gps.finished()
        val runs = activities.map {
            DigestRun(localDateOf(it.startedAt, it.zoneId), it.type == ActivityType.RUN, it.distanceM, it.movingTimeSec)
        }
        val efforts = gps.observeRunEfforts().first()
        val all = efforts.map { RunEffort(it.activityId, it.startedAt, it.distanceM, it.durationSec) }
        val runPrs = activities.filter { a ->
            a.type == ActivityType.RUN &&
                localDateOf(a.startedAt, a.zoneId).let { it >= weekStart && it < end }
        }
            .flatMap { a ->
                val mine = all.filter { it.activityId == a.id }.map { Effort(it.distanceM, it.durationSec) }
                RunningPrs.flag(mine, a.startedAt, isRun = true, all).filter { it.isPr }
                    .map { "${BestEfforts.label(it.distanceM)} ${Units.formatDuration(it.durationSec.toLong())}" }
            }
        val zone = time.zone()
        val deloads = dao.deloadedExercises(
            weekStart.atStartOfDay(zone).toInstant().toEpochMilli(),
            end.atStartOfDay(zone).toInstant().toEpochMilli(),
        )
        val weights = bodyDao.observeAll().first().filter { it.type == BodyMetricType.WEIGHT }.mapNotNull { m ->
            runCatching { LocalDate.parse(m.date) }.getOrNull()?.let { DatedValue(it, Units.fromKg(m.value, s.unitBodyWeight)) }
        }
        return DigestInput(weekStart, sets, infos, sessions, runs, runPrs, deloads, weights, s)
    }

    companion object {
        private const val MS_PER_MIN = 60_000L
        private const val SEC_PER_MIN = 60L

        const val SYSTEM_PROMPT =
            "You are a concise, encouraging strength and running coach reviewing one week of training for one person. " +
                "You get a JSON summary from their workout log (IronLog). Write the review in plain text: no markdown " +
                "headings, tables or bold. Use '- ' for bullets. About 200 words at most, in the units given.\n" +
                "Cover, in this order: a one-line verdict on the week; what went well (PRs, upward trends, consistency); " +
                "what to watch (stalled lifts, deloads, muscles below or above the weekly set target, missed sessions " +
                "compared with previous weeks, running load); and two or three concrete suggestions for next week.\n" +
                "Only use numbers that are in the data. Don't give medical advice. If the data is thin, say so briefly."
    }
}
