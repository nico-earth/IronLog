package app.ironlog.ui.nav

import kotlinx.serialization.Serializable

// Type-safe Navigation Compose routes (SPEC §7 screen list).

@Serializable object OnboardingRoute

@Serializable object HomeRoute

@Serializable object HistoryRoute

@Serializable object ProgressRoute

@Serializable object LibraryRoute

/** Food tab / diary (meal logger, MF0). */
@Serializable object FoodRoute

// Meal logger pages (MF1). Ids 0 = new. [FoodPickerRoute.date] is an ISO local date.
@Serializable data class PhotoEstimateRoute(val slotId: Long, val date: String)

@Serializable data class FoodPickerRoute(val slotId: Long, val date: String, val recipes: Boolean = false, val scan: Boolean = false)

/** A recipe or template someone sent (N11.2). */
@Serializable data class FoodImportRoute(val uri: String)

@Serializable data class FoodDetailRoute(val foodId: Long)

@Serializable data class RecipeEditorRoute(val foodId: Long = 0, val copy: Boolean = false)

@Serializable object TemplatesRoute

@Serializable object NutritionRoute

@Serializable data class TemplateEditorRoute(val templateId: Long = 0)

@Serializable object TargetsRoute

@Serializable object MealSlotsRoute

@Serializable data class WorkoutRoute(val sessionId: Long)

@Serializable data class FinishRoute(val sessionId: Long)

@Serializable data class RoutinePreviewRoute(val routineId: Long)

@Serializable data class RoutineEditorRoute(val routineId: Long = 0)

@Serializable object ProgramsRoute

@Serializable data class ProgramEditorRoute(val programId: Long = 0)

@Serializable data class SessionDetailRoute(val sessionId: Long)

@Serializable data class ExerciseDetailRoute(val exerciseId: Long)

/** [returnResult]: put the saved id into the previous entry's SavedStateHandle under [CREATED_EXERCISE_KEY]. */
@Serializable data class ExerciseEditorRoute(val exerciseId: Long = 0, val name: String = "", val returnResult: Boolean = false)

@Serializable object SettingsRoute

@Serializable object PlatesRoute

@Serializable object PlateCalculatorRoute

@Serializable object BackupRoute

@Serializable object HealthConnectRoute

@Serializable object StepsRoute

@Serializable object AiReviewSettingsRoute

@Serializable object JefitImportRoute

@Serializable object JefitPlanImportRoute

@Serializable object AdidasImportRoute

const val CREATED_EXERCISE_KEY = "created_exercise_id"

@Serializable object BodyRoute

@Serializable object CaliperRoute

// M3: runs and cardio. programDayId 0 = not from a program day.
@Serializable data class PreRunRoute(val programDayId: Long = 0)

@Serializable object LiveRunRoute

@Serializable data class RunDetailRoute(val activityId: Long, val justFinished: Boolean = false)

@Serializable data class CardioEntryRoute(val programDayId: Long = 0)

@Serializable object SamsungChecklistRoute
@Serializable object HealthNoticeRoute

@Serializable object GpsDiagnosticsRoute
