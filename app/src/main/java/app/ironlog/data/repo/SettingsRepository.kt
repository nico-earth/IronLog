package app.ironlog.data.repo

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.ironlog.domain.model.AppSettings
import app.ironlog.domain.model.DistanceUnit
import app.ironlog.domain.model.E1rmFormula
import app.ironlog.domain.model.FoodSettings
import app.ironlog.domain.model.NutritionProfile
import app.ironlog.domain.model.ProgressionRule
import app.ironlog.domain.model.ThemeMode
import app.ironlog.domain.model.WeightUnit
import java.time.DayOfWeek
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** DataStore-backed settings (SPEC §5.5 keys, F14). */
@Singleton
class SettingsRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) {
    private object Keys {
        val UNIT_WEIGHT = stringPreferencesKey("unitWeight")
        val UNIT_DISTANCE = stringPreferencesKey("unitDistance")
        val UNIT_BODY_WEIGHT = stringPreferencesKey("unitBodyWeight")
        val SHOW_RPE = booleanPreferencesKey("showRpeColumn")
        val REST_COMPOUND = intPreferencesKey("defaultRestCompoundSec")
        val REST_ISOLATION = intPreferencesKey("defaultRestIsolationSec")
        val REST_SOUND = booleanPreferencesKey("restTimerSound")
        val REST_VIBRATE = booleanPreferencesKey("restTimerVibrate")
        val KEEP_SCREEN_ON = booleanPreferencesKey("keepScreenOnDuringWorkout")
        val HOLD_TO_LOG = intPreferencesKey("holdToLogSec")
        val USER_ID = stringPreferencesKey("userId")
        val MAX_WORKOUT = intPreferencesKey("maxWorkoutMin")
        val FIRST_DAY = stringPreferencesKey("firstDayOfWeek")
        val E1RM = stringPreferencesKey("e1rmFormula")
        val PROGRESSION = stringPreferencesKey("progressionDefault")
        val SECONDARY_WEIGHT = doublePreferencesKey("secondaryMuscleSetWeight")
        val TARGET_MIN = intPreferencesKey("weeklySetTargetMin")
        val TARGET_MAX = intPreferencesKey("weeklySetTargetMax")
        val STREAK_MIN = intPreferencesKey("streakMinSessions")
        val THEME = stringPreferencesKey("themeMode")
        val ONBOARDING_DONE = booleanPreferencesKey("onboardingDone")
        val HEALTH_NOTICE = booleanPreferencesKey("healthNoticeAccepted")
        val GPS_AUTO_PAUSE = booleanPreferencesKey("gpsAutoPause")
        val GPS_AUDIO_CUES = booleanPreferencesKey("gpsAudioCues")
        val MAP_TILES = booleanPreferencesKey("mapTiles")
        val BATTERY_PROMPT = booleanPreferencesKey("batteryPromptShown")
        val DEBUG_PLAYBACK = booleanPreferencesKey("debugGpsPlayback")

        // Meal logger (MEAL-LOGGER-SPEC §4.5, §4.7).
        val FOOD_TAB = booleanPreferencesKey("food.tabEnabled")
        val FOOD_ENERGY = stringPreferencesKey("food.energyUnit")
        val FOOD_SYSTEM = stringPreferencesKey("food.measureSystem")
        val FOOD_ONLINE = booleanPreferencesKey("food.onlineLookups")
        val FOOD_REGION = stringPreferencesKey("food.region")
        val FOOD_IMAGES = booleanPreferencesKey("food.loadImages")
        val FOOD_EXTRA = booleanPreferencesKey("food.showExtraNutrients")
        val FOOD_PIES = booleanPreferencesKey("food.macroPies")
        val FOOD_CHECK_IN = stringPreferencesKey("food.checkInDay")
        val FOOD_CHECK_IN_ON = booleanPreferencesKey("food.checkInOn")
        val P_SEX = stringPreferencesKey("food.profile.sex")
        val P_BIRTH_YEAR = intPreferencesKey("food.profile.birthYear")
        val P_HEIGHT = doublePreferencesKey("food.profile.heightCm")
        val P_ACTIVITY = stringPreferencesKey("food.profile.activity")
        val P_GOAL = stringPreferencesKey("food.profile.goal")
        val P_RATE = doublePreferencesKey("food.profile.ratePctPerWeek")
        val P_PROTEIN = doublePreferencesKey("food.profile.proteinGPerKg")
        val P_FAT = doublePreferencesKey("food.profile.fatPctKcal")
        val P_BOOST = doublePreferencesKey("food.profile.trainingDayBoostPct")
        val P_DAY_MODE = stringPreferencesKey("food.profile.trainingDayMode")
        val P_DAY_SINCE = stringPreferencesKey("food.profile.trainingDaySince")
    }

    val settings: Flow<AppSettings> = dataStore.data.map { it.toSettings() }

    suspend fun current(): AppSettings = settings.first()

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        val unitWeight = enumOr(this[Keys.UNIT_WEIGHT], d.unitWeight)
        return AppSettings(
            unitWeight = unitWeight,
            unitDistance = enumOr(this[Keys.UNIT_DISTANCE], d.unitDistance),
            // Until it's picked once, body weight keeps showing in the unit it used to share with lifting.
            unitBodyWeight = enumOr(this[Keys.UNIT_BODY_WEIGHT], unitWeight),
            showRpeColumn = this[Keys.SHOW_RPE] ?: d.showRpeColumn,
            defaultRestCompoundSec = this[Keys.REST_COMPOUND] ?: d.defaultRestCompoundSec,
            defaultRestIsolationSec = this[Keys.REST_ISOLATION] ?: d.defaultRestIsolationSec,
            restTimerSound = this[Keys.REST_SOUND] ?: d.restTimerSound,
            restTimerVibrate = this[Keys.REST_VIBRATE] ?: d.restTimerVibrate,
            keepScreenOnDuringWorkout = this[Keys.KEEP_SCREEN_ON] ?: d.keepScreenOnDuringWorkout,
            holdToLogSec = this[Keys.HOLD_TO_LOG] ?: d.holdToLogSec,
            userId = this[Keys.USER_ID] ?: d.userId,
            maxWorkoutMin = this[Keys.MAX_WORKOUT] ?: d.maxWorkoutMin,
            firstDayOfWeek = enumOr(this[Keys.FIRST_DAY], d.firstDayOfWeek),
            e1rmFormula = enumOr(this[Keys.E1RM], d.e1rmFormula),
            progressionDefault = enumOr(this[Keys.PROGRESSION], d.progressionDefault),
            secondaryMuscleSetWeight = this[Keys.SECONDARY_WEIGHT] ?: d.secondaryMuscleSetWeight,
            weeklySetTargetMin = this[Keys.TARGET_MIN] ?: d.weeklySetTargetMin,
            weeklySetTargetMax = this[Keys.TARGET_MAX] ?: d.weeklySetTargetMax,
            streakMinSessions = this[Keys.STREAK_MIN] ?: d.streakMinSessions,
            themeMode = enumOr(this[Keys.THEME], d.themeMode),
            onboardingDone = this[Keys.ONBOARDING_DONE] ?: d.onboardingDone,
            healthNoticeAccepted = this[Keys.HEALTH_NOTICE] ?: d.healthNoticeAccepted,
            gpsAutoPause = this[Keys.GPS_AUTO_PAUSE] ?: d.gpsAutoPause,
            gpsAudioCues = this[Keys.GPS_AUDIO_CUES] ?: d.gpsAudioCues,
            mapTiles = this[Keys.MAP_TILES] ?: d.mapTiles,
            batteryPromptShown = this[Keys.BATTERY_PROMPT] ?: d.batteryPromptShown,
            debugGpsPlayback = this[Keys.DEBUG_PLAYBACK] ?: d.debugGpsPlayback,
            food = toFood(d.food),
        )
    }

    private fun Preferences.toFood(d: FoodSettings): FoodSettings {
        val p = d.profile
        return FoodSettings(
            tabEnabled = this[Keys.FOOD_TAB] ?: d.tabEnabled,
            energyUnit = enumOr(this[Keys.FOOD_ENERGY], d.energyUnit),
            measureSystem = enumOr(this[Keys.FOOD_SYSTEM], d.measureSystem),
            onlineLookups = this[Keys.FOOD_ONLINE] ?: d.onlineLookups,
            region = enumOr(this[Keys.FOOD_REGION], d.region),
            loadImages = this[Keys.FOOD_IMAGES] ?: d.loadImages,
            showExtraNutrients = this[Keys.FOOD_EXTRA] ?: d.showExtraNutrients,
            macroPies = this[Keys.FOOD_PIES] ?: d.macroPies,
            checkInDay = this[Keys.FOOD_CHECK_IN]?.let { n -> DayOfWeek.entries.firstOrNull { it.name == n } },
            checkInOn = this[Keys.FOOD_CHECK_IN_ON] ?: d.checkInOn,
            profile = NutritionProfile(
                sex = enumOr(this[Keys.P_SEX], p.sex),
                birthYear = this[Keys.P_BIRTH_YEAR],
                heightCm = this[Keys.P_HEIGHT],
                activity = enumOr(this[Keys.P_ACTIVITY], p.activity),
                goal = enumOr(this[Keys.P_GOAL], p.goal),
                ratePctPerWeek = this[Keys.P_RATE] ?: p.ratePctPerWeek,
                proteinGPerKg = this[Keys.P_PROTEIN] ?: p.proteinGPerKg,
                fatPctKcal = this[Keys.P_FAT] ?: p.fatPctKcal,
                trainingDayBoostPct = this[Keys.P_BOOST] ?: p.trainingDayBoostPct,
                trainingDayMode = enumOr(this[Keys.P_DAY_MODE], p.trainingDayMode),
                trainingDaySince = this[Keys.P_DAY_SINCE]?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            ),
        )
    }

    /** Writes every food setting at once (settings screen, wizard, backup restore). */
    suspend fun setFood(f: FoodSettings) = dataStore.edit {
        it[Keys.FOOD_TAB] = f.tabEnabled
        it[Keys.FOOD_ENERGY] = f.energyUnit.name
        it[Keys.FOOD_SYSTEM] = f.measureSystem.name
        it[Keys.FOOD_ONLINE] = f.onlineLookups
        it[Keys.FOOD_REGION] = f.region.name
        it[Keys.FOOD_IMAGES] = f.loadImages
        it[Keys.FOOD_EXTRA] = f.showExtraNutrients
        it[Keys.FOOD_PIES] = f.macroPies
        if (f.checkInDay != null) it[Keys.FOOD_CHECK_IN] = f.checkInDay.name else it.remove(Keys.FOOD_CHECK_IN)
        it[Keys.FOOD_CHECK_IN_ON] = f.checkInOn
        val p = f.profile
        it[Keys.P_SEX] = p.sex.name
        if (p.birthYear != null) it[Keys.P_BIRTH_YEAR] = p.birthYear else it.remove(Keys.P_BIRTH_YEAR)
        if (p.heightCm != null) it[Keys.P_HEIGHT] = p.heightCm else it.remove(Keys.P_HEIGHT)
        it[Keys.P_ACTIVITY] = p.activity.name
        it[Keys.P_GOAL] = p.goal.name
        it[Keys.P_RATE] = p.ratePctPerWeek
        it[Keys.P_PROTEIN] = p.proteinGPerKg
        it[Keys.P_FAT] = p.fatPctKcal
        it[Keys.P_BOOST] = p.trainingDayBoostPct
        it[Keys.P_DAY_MODE] = p.trainingDayMode.name
        p.trainingDaySince?.let { d -> it[Keys.P_DAY_SINCE] = d.toString() } ?: it.remove(Keys.P_DAY_SINCE)
    }

    suspend fun updateFood(transform: (FoodSettings) -> FoodSettings) = setFood(transform(current().food))

    suspend fun setUnitWeight(v: WeightUnit) = dataStore.edit { it[Keys.UNIT_WEIGHT] = v.name }
    suspend fun setUnitDistance(v: DistanceUnit) = dataStore.edit { it[Keys.UNIT_DISTANCE] = v.name }
    suspend fun setUnitBodyWeight(v: WeightUnit) = dataStore.edit { it[Keys.UNIT_BODY_WEIGHT] = v.name }
    suspend fun setShowRpe(v: Boolean) = dataStore.edit { it[Keys.SHOW_RPE] = v }
    suspend fun setRestCompound(sec: Int) = dataStore.edit { it[Keys.REST_COMPOUND] = sec }
    suspend fun setRestIsolation(sec: Int) = dataStore.edit { it[Keys.REST_ISOLATION] = sec }
    suspend fun setRestSound(v: Boolean) = dataStore.edit { it[Keys.REST_SOUND] = v }
    suspend fun setRestVibrate(v: Boolean) = dataStore.edit { it[Keys.REST_VIBRATE] = v }
    suspend fun setKeepScreenOn(v: Boolean) = dataStore.edit { it[Keys.KEEP_SCREEN_ON] = v }
    suspend fun setHoldToLogSec(v: Int) = dataStore.edit { it[Keys.HOLD_TO_LOG] = v }
    suspend fun setMaxWorkoutMin(v: Int) = dataStore.edit { it[Keys.MAX_WORKOUT] = v }
    suspend fun setUserId(v: String) = dataStore.edit { it[Keys.USER_ID] = v.trim() }
    suspend fun setFirstDayOfWeek(v: DayOfWeek) = dataStore.edit { it[Keys.FIRST_DAY] = v.name }
    suspend fun setE1rmFormula(v: E1rmFormula) = dataStore.edit { it[Keys.E1RM] = v.name }
    suspend fun setProgressionDefault(v: ProgressionRule) = dataStore.edit { it[Keys.PROGRESSION] = v.name }
    suspend fun setSecondaryWeight(v: Double) = dataStore.edit { it[Keys.SECONDARY_WEIGHT] = v }
    suspend fun setWeeklySetTargets(min: Int, max: Int) = dataStore.edit {
        it[Keys.TARGET_MIN] = min
        it[Keys.TARGET_MAX] = max
    }
    suspend fun setStreakMinSessions(v: Int) = dataStore.edit { it[Keys.STREAK_MIN] = v }
    suspend fun setTheme(v: ThemeMode) = dataStore.edit { it[Keys.THEME] = v.name }
    suspend fun setOnboardingDone(v: Boolean) = dataStore.edit { it[Keys.ONBOARDING_DONE] = v }
    suspend fun setHealthNoticeAccepted(v: Boolean) = dataStore.edit { it[Keys.HEALTH_NOTICE] = v }
    suspend fun setGpsAutoPause(v: Boolean) = dataStore.edit { it[Keys.GPS_AUTO_PAUSE] = v }
    suspend fun setGpsAudioCues(v: Boolean) = dataStore.edit { it[Keys.GPS_AUDIO_CUES] = v }
    suspend fun setMapTiles(v: Boolean) = dataStore.edit { it[Keys.MAP_TILES] = v }
    suspend fun setBatteryPromptShown(v: Boolean) = dataStore.edit { it[Keys.BATTERY_PROMPT] = v }
    suspend fun setDebugGpsPlayback(v: Boolean) = dataStore.edit { it[Keys.DEBUG_PLAYBACK] = v }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
        name?.let { n -> enumValues<T>().firstOrNull { it.name == n } } ?: default
}
