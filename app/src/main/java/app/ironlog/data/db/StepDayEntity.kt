package app.ironlog.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Steps the phone counted on one local [date] (ISO). Kept here so the history survives Health Connect clearing its own. */
@Entity(tableName = "step_day")
data class StepDayEntity(
    @PrimaryKey val date: String,
    val steps: Int,
    val updatedAt: Long,
)

@Dao
interface StepDao {
    @Query("SELECT * FROM step_day ORDER BY date")
    fun observeAll(): Flow<List<StepDayEntity>>

    @Query("SELECT steps FROM step_day WHERE date = :date")
    fun observeDay(date: String): Flow<Int?>

    @Query("SELECT * FROM step_day ORDER BY date")
    suspend fun all(): List<StepDayEntity>

    @Query("SELECT MAX(date) FROM step_day")
    suspend fun lastDate(): String?

    @Upsert
    suspend fun upsert(days: List<StepDayEntity>)

    @Query("DELETE FROM step_day")
    suspend fun clear()
}
