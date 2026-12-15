package app.ironlog.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import app.ironlog.domain.model.FoodSource
import kotlinx.coroutines.flow.Flow

/** Meal logger (DB v10). MF0: slots, seed foods, day logs and targets; MF1 adds the logging operations. */
@Dao
interface NutritionDao {
    @Query("SELECT * FROM meal_slot WHERE isActive = 1 ORDER BY sortOrder")
    fun observeActiveSlots(): Flow<List<MealSlotEntity>>

    @Query("SELECT COUNT(*) FROM meal_slot")
    suspend fun slotCount(): Int

    @Insert
    suspend fun insertSlots(slots: List<MealSlotEntity>)

    @Query("SELECT * FROM food_log WHERE date = :date ORDER BY mealSlotId, sortOrder, id")
    fun observeDay(date: String): Flow<List<FoodLogEntity>>

    // --- Generic food seed ---

    @Query("SELECT * FROM food WHERE source = 'GENERIC'")
    suspend fun seedFoods(): List<FoodEntity>

    @Query("SELECT m.* FROM food_measure m JOIN food f ON f.id = m.foodId WHERE f.source = 'GENERIC'")
    suspend fun measuresOfSeedFoods(): List<FoodMeasureEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertFood(food: FoodEntity): Long

    @Update
    suspend fun updateFood(food: FoodEntity)

    @Query("SELECT * FROM food WHERE id = :id")
    suspend fun food(id: Long): FoodEntity?

    @Insert
    suspend fun insertMeasures(measures: List<FoodMeasureEntity>)

    @Query("SELECT * FROM food WHERE deletedAt IS NULL AND isHidden = 0")
    suspend fun searchableFoods(): List<FoodEntity>

    @Query("SELECT * FROM food_measure WHERE foodId = :foodId ORDER BY isDefault DESC, id")
    suspend fun measures(foodId: Long): List<FoodMeasureEntity>

    @Query("SELECT COUNT(*) FROM food WHERE source = 'GENERIC'")
    suspend fun seedFoodCount(): Int

    // --- Foods (MF1) ---

    /** Light rows for the in-memory search index; nutrients are only read for the rows shown. */
    @Query(
        "SELECT id, name, brand, aliases, source, isFavorite, " +
            "EXISTS(SELECT 1 FROM recipe r WHERE r.foodId = food.id AND r.isArchived = 1) AS isArchived " +
            "FROM food WHERE deletedAt IS NULL AND isHidden = 0",
    )
    fun observeFoodNames(): Flow<List<FoodName>>

    @Query("SELECT * FROM food WHERE id IN (:ids)")
    suspend fun foods(ids: List<Long>): List<FoodEntity>

    @Query("SELECT * FROM food WHERE id = :id")
    fun observeFood(id: Long): Flow<FoodEntity?>

    @Query("SELECT * FROM food WHERE barcode = :barcode AND deletedAt IS NULL LIMIT 1")
    suspend fun foodByBarcode(barcode: String): FoodEntity?

    @Query("UPDATE food SET isFavorite = :on WHERE id = :id")
    suspend fun setFavourite(id: Long, on: Boolean)

    @Query("SELECT * FROM food_measure WHERE foodId IN (:foodIds) ORDER BY isDefault DESC, id")
    suspend fun measuresOf(foodIds: List<Long>): List<FoodMeasureEntity>

    @Query("SELECT * FROM food_measure WHERE foodId = :foodId ORDER BY isDefault DESC, id")
    fun observeMeasures(foodId: Long): Flow<List<FoodMeasureEntity>>

    @Insert
    suspend fun insertMeasure(m: FoodMeasureEntity): Long

    @Update
    suspend fun updateMeasure(m: FoodMeasureEntity)

    @Query("DELETE FROM food_measure WHERE id = :id")
    suspend fun deleteMeasure(id: Long)

    /** Items that used a deleted measure keep their weight, in grams (or ml). */
    @Query(
        "UPDATE meal_template_item SET enteredUnit = CASE WHEN amountG IS NOT NULL THEN 'G' ELSE 'ML' END, " +
            "enteredQty = COALESCE(amountG, amountMl, enteredQty), measureId = NULL WHERE measureId = :id",
    )
    suspend fun freezeTemplateItems(id: Long)

    @Query(
        "UPDATE recipe_ingredient SET enteredUnit = CASE WHEN amountG IS NOT NULL THEN 'G' ELSE 'ML' END, " +
            "enteredQty = COALESCE(amountG, amountMl, enteredQty), measureId = NULL WHERE measureId = :id",
    )
    suspend fun freezeIngredients(id: Long)

    // --- Use of foods (Recent, Frequent, last amount) ---

    @Query(
        "SELECT foodId, mealSlotId AS slotId, MAX(createdAt) AS lastAt, SUM(CASE WHEN createdAt >= :since THEN 1 ELSE 0 END) AS count90 " +
            "FROM food_log WHERE foodId IS NOT NULL GROUP BY foodId, mealSlotId",
    )
    fun observeUses(since: Long): Flow<List<FoodUseRow>>

    @Query("SELECT * FROM food_log WHERE foodId = :foodId ORDER BY createdAt DESC, id DESC LIMIT 1")
    suspend fun lastLog(foodId: Long): FoodLogEntity?

    @Query("SELECT * FROM food_log WHERE id IN (SELECT MAX(id) FROM food_log WHERE foodId IN (:foodIds) GROUP BY foodId)")
    suspend fun lastLogs(foodIds: List<Long>): List<FoodLogEntity>

    // --- Diary ---

    @Insert
    suspend fun insertLogs(logs: List<FoodLogEntity>): List<Long>

    @Update
    suspend fun updateLogs(logs: List<FoodLogEntity>)

    @Query("SELECT * FROM food_log WHERE id IN (:ids) ORDER BY sortOrder, id")
    suspend fun logs(ids: List<Long>): List<FoodLogEntity>

    @Query("DELETE FROM food_log WHERE id IN (:ids)")
    suspend fun deleteLogs(ids: List<Long>)

    @Query("SELECT * FROM food_log WHERE date = :date ORDER BY mealSlotId, sortOrder, id")
    suspend fun day(date: String): List<FoodLogEntity>

    @Query("SELECT COALESCE(MAX(sortOrder), -1) + 1 FROM food_log WHERE date = :date AND mealSlotId = :slotId")
    suspend fun nextOrder(date: String, slotId: Long): Int

    /** Per slot, the last day before [date] (and not before [from]) with entries: the "Copy yesterday / from Tue" source. */
    @Query("SELECT mealSlotId AS slotId, MAX(date) AS date FROM food_log WHERE date < :date AND date >= :from GROUP BY mealSlotId")
    fun observeCopySources(date: String, from: String): Flow<List<CopySource>>

    /** Entries from before vitamins and minerals were stored, whose food has them now. */
    @Query("SELECT l.* FROM food_log l JOIN food f ON f.id = l.foodId WHERE l.micros IS NULL AND f.micros IS NOT NULL")
    suspend fun logsWithoutMicros(): List<FoodLogEntity>

    @Query("SELECT * FROM food_log WHERE date BETWEEN :from AND :to ORDER BY date")
    fun observeRange(from: String, to: String): Flow<List<FoodLogEntity>>

    /** Recipes without vitamins and minerals although an ingredient has them. */
    @Query(
        "SELECT DISTINCT r.foodId FROM recipe r JOIN food f ON f.id = r.foodId JOIN recipe_ingredient i ON i.recipeId = r.id " +
            "JOIN food x ON x.id = i.foodId WHERE f.micros IS NULL AND x.micros IS NOT NULL",
    )
    suspend fun recipesWithoutMicros(): List<Long>

    @Query("SELECT * FROM food_log WHERE foodId = :foodId AND date >= :from")
    suspend fun logsOfFoodSince(foodId: Long, from: String): List<FoodLogEntity>

    // --- Slots ---

    @Query("SELECT * FROM meal_slot ORDER BY isActive DESC, sortOrder, id")
    fun observeSlots(): Flow<List<MealSlotEntity>>

    @Insert
    suspend fun insertSlot(slot: MealSlotEntity): Long

    @Update
    suspend fun updateSlots(slots: List<MealSlotEntity>)

    // --- Templates ---

    @Transaction
    @Query("SELECT * FROM meal_template ORDER BY isFavorite DESC, useCount DESC, sortOrder, id")
    fun observeTemplates(): Flow<List<TemplateWithItems>>

    @Transaction
    @Query("SELECT * FROM meal_template WHERE id = :id")
    suspend fun template(id: Long): TemplateWithItems?

    @Insert
    suspend fun insertTemplate(t: MealTemplateEntity): Long

    @Update
    suspend fun updateTemplate(t: MealTemplateEntity)

    @Query("DELETE FROM meal_template WHERE id = :id")
    suspend fun deleteTemplate(id: Long)

    @Insert
    suspend fun insertTemplateItems(items: List<MealTemplateItemEntity>)

    @Query("DELETE FROM meal_template_item WHERE templateId = :templateId")
    suspend fun deleteTemplateItems(templateId: Long)

    // --- Recipes ---

    @Transaction
    @Query("SELECT * FROM recipe WHERE foodId = :foodId")
    suspend fun recipeOfFood(foodId: Long): RecipeWithIngredients?

    @Transaction
    @Query("SELECT * FROM recipe")
    suspend fun recipes(): List<RecipeWithIngredients>

    @Insert
    suspend fun insertRecipe(r: RecipeEntity): Long

    @Update
    suspend fun updateRecipe(r: RecipeEntity)

    @Query("UPDATE recipe SET isArchived = :on, updatedAt = :now WHERE foodId = :foodId")
    suspend fun setArchived(foodId: Long, on: Boolean, now: Long)

    @Insert
    suspend fun insertIngredients(items: List<RecipeIngredientEntity>)

    @Query("DELETE FROM recipe_ingredient WHERE recipeId = :recipeId")
    suspend fun deleteIngredients(recipeId: Long)

    /** Starts of finished workouts and runs since [since], for the AUTO activity level (N7.2). */
    @Query(
        "SELECT startedAt, zoneId FROM session WHERE status = 'FINISHED' AND startedAt >= :since UNION ALL " +
            "SELECT startedAt, zoneId FROM gps_activity WHERE status = 'FINISHED' AND type != 'WALK' AND startedAt >= :since",
    )
    suspend fun trainingStartsSince(since: Long): List<TrainingStart>
}

/** Daily targets, and what makes a day a lifting day (N7). */
@Dao
interface TargetDao {
    /** The target in force on [date] (ISO dates sort as text). */
    @Query("SELECT * FROM nutrition_target WHERE effectiveFrom <= :date ORDER BY effectiveFrom DESC, id DESC LIMIT 1")
    fun observeTargetOn(date: String): Flow<NutritionTargetEntity?>

    @Query("SELECT * FROM nutrition_target ORDER BY effectiveFrom DESC, id DESC")
    fun observeTargets(): Flow<List<NutritionTargetEntity>>

    @Insert
    suspend fun insertTarget(t: NutritionTargetEntity): Long

    @Query("DELETE FROM nutrition_target WHERE effectiveFrom = :date")
    suspend fun deleteTargetsOn(date: String)

    // --- Days (N7.4) ---

    @Query("SELECT * FROM nutrition_day WHERE date BETWEEN :from AND :to")
    fun observeDays(from: String, to: String): Flow<List<NutritionDayEntity>>

    @Query("SELECT * FROM nutrition_day WHERE date = :date")
    suspend fun nutritionDay(date: String): NutritionDayEntity?

    @Upsert
    suspend fun upsertDay(day: NutritionDayEntity)

    /** Workouts, cardio and GPS activities of some days: which of them were lifting days. */
    @Query(
        "SELECT startedAt, zoneId, kind = 'GYM' AS lifted, status = 'FINISHED' AS finished, programDayId, routineId FROM session " +
            "WHERE status != 'DISCARDED' AND startedAt >= :from AND startedAt < :to UNION ALL " +
            "SELECT startedAt, zoneId, 0 AS lifted, 1 AS finished, programDayId, NULL AS routineId FROM gps_activity " +
            "WHERE status = 'FINISHED' AND startedAt >= :from AND startedAt < :to",
    )
    fun observeTrainings(from: Long, to: Long): Flow<List<TrainingRow>>
}

data class TrainingRow(
    val startedAt: Long,
    val zoneId: String,
    val lifted: Boolean,
    val finished: Boolean,
    val programDayId: Long?,
    val routineId: Long?,
)

data class TrainingStart(val startedAt: Long, val zoneId: String)

data class FoodName(
    val id: Long,
    val name: String,
    val brand: String?,
    val aliases: String?,
    val source: FoodSource,
    val isFavorite: Boolean,
    /** A recipe put away (N5.5): only listed under "archived". */
    val isArchived: Boolean,
)

data class FoodUseRow(val foodId: Long, val slotId: Long, val lastAt: Long, val count90: Int)

data class CopySource(val slotId: Long, val date: String)

data class TemplateWithItems(
    @Embedded val template: MealTemplateEntity,
    @Relation(parentColumn = "id", entityColumn = "templateId") val items: List<MealTemplateItemEntity>,
)

data class RecipeWithIngredients(
    @Embedded val recipe: RecipeEntity,
    @Relation(parentColumn = "id", entityColumn = "recipeId") val ingredients: List<RecipeIngredientEntity>,
)

/** Whole-table reads, inserts and clears for backup / restore (N9). */
@Dao
interface NutritionBackupDao {
    @Query("SELECT * FROM food ORDER BY id")
    suspend fun foods(): List<FoodEntity>

    @Query("SELECT * FROM food_measure ORDER BY id")
    suspend fun measures(): List<FoodMeasureEntity>

    @Query("SELECT * FROM recipe ORDER BY id")
    suspend fun recipes(): List<RecipeEntity>

    @Query("SELECT * FROM recipe_ingredient ORDER BY recipeId, sortOrder, id")
    suspend fun ingredients(): List<RecipeIngredientEntity>

    @Query("SELECT * FROM meal_slot ORDER BY sortOrder, id")
    suspend fun slots(): List<MealSlotEntity>

    @Query("SELECT * FROM food_log ORDER BY date, mealSlotId, sortOrder, id")
    suspend fun logs(): List<FoodLogEntity>

    @Query("SELECT * FROM meal_template ORDER BY sortOrder, id")
    suspend fun templates(): List<MealTemplateEntity>

    @Query("SELECT * FROM meal_template_item ORDER BY templateId, sortOrder, id")
    suspend fun templateItems(): List<MealTemplateItemEntity>

    @Query("SELECT * FROM nutrition_target ORDER BY effectiveFrom, id")
    suspend fun targets(): List<NutritionTargetEntity>

    @Query("SELECT * FROM nutrition_day ORDER BY date")
    suspend fun days(): List<NutritionDayEntity>

    @Insert
    suspend fun insertFood(f: FoodEntity): Long

    @Update
    suspend fun updateFood(f: FoodEntity)

    @Insert
    suspend fun insertMeasure(m: FoodMeasureEntity): Long

    @Insert
    suspend fun insertRecipe(r: RecipeEntity): Long

    @Insert
    suspend fun insertIngredients(list: List<RecipeIngredientEntity>)

    @Insert
    suspend fun insertSlot(s: MealSlotEntity): Long

    @Insert
    suspend fun insertLogs(list: List<FoodLogEntity>)

    @Insert
    suspend fun insertTemplate(t: MealTemplateEntity): Long

    @Insert
    suspend fun insertTemplateItems(list: List<MealTemplateItemEntity>)

    @Insert
    suspend fun insertTargets(list: List<NutritionTargetEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDays(list: List<NutritionDayEntity>)

    @Query("DELETE FROM food_log")
    suspend fun clearLogs()

    @Query("DELETE FROM meal_template")
    suspend fun clearTemplates()

    @Query("DELETE FROM recipe")
    suspend fun clearRecipes()

    @Query("DELETE FROM meal_slot")
    suspend fun clearSlots()

    @Query("DELETE FROM nutrition_target")
    suspend fun clearTargets()

    @Query("DELETE FROM nutrition_day")
    suspend fun clearDays()

    /** Keeps the bundled seed foods and their USDA measures; everything the user added goes. */
    @Query("DELETE FROM food_measure WHERE source != 'SEED'")
    suspend fun clearUserMeasures()

    @Query("DELETE FROM food WHERE source != 'GENERIC'")
    suspend fun clearUserFoods()

    @Query("UPDATE food SET isFavorite = 0, isHidden = 0, lastUnit = NULL WHERE source = 'GENERIC'")
    suspend fun resetSeedFoodState()
}
