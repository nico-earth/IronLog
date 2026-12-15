package app.ironlog.data.food

import androidx.room.withTransaction
import app.ironlog.data.db.FoodEntity
import app.ironlog.data.db.IronLogDatabase
import app.ironlog.data.db.NutritionDao
import app.ironlog.data.repo.TimeSource
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.TypedAmount
import app.ironlog.domain.model.FoodSource
import app.ironlog.domain.model.FoodUnit
import app.ironlog.domain.model.LogMethod
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** A portion as confirmed by the user: [values] are for all of its [grams]. */
data class ConfirmedPortion(val name: String, val grams: Double, val values: Nutrients)

/** What was logged from a photo, for Undo. */
data class LoggedEstimate(val logs: List<Long>, val foods: List<Long>)

/** Meals logged from a photo (N12.3): each item becomes a food marked as an estimate, and an entry in the diary. */
@Singleton
class MealEstimates @Inject constructor(
    private val db: IronLogDatabase,
    private val dao: NutritionDao,
    private val diary: DiaryRepository,
    private val foods: FoodRepository,
    private val time: TimeSource,
) {
    suspend fun log(date: LocalDate, slotId: Long, items: List<ConfirmedPortion>): LoggedEstimate = db.withTransaction {
        val now = time.now()
        val picks = items.filter { it.grams > 0 }.map { i ->
            val food = FoodEntity(
                uuid = UUID.randomUUID().toString(),
                name = i.name.trim().ifEmpty { "Meal" },
                source = FoodSource.AI_ESTIMATE,
                kcal = 0.0,
                proteinG = 0.0,
                carbsG = 0.0,
                fatG = 0.0,
                createdAt = now,
                updatedAt = now,
            ).withNutrients(i.values * (PER / i.grams))
            FoodPick(dao.insertFood(food), TypedAmount(i.grams, FoodUnit.G))
        }
        LoggedEstimate(diary.log(date, slotId, picks, LogMethod.AI_PHOTO), picks.map { it.foodId })
    }

    suspend fun undo(l: LoggedEstimate): Unit = db.withTransaction {
        diary.delete(l.logs)
        l.foods.forEach { foods.delete(it) }
    }

    private companion object {
        const val PER = 100.0
    }
}
