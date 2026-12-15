package app.ironlog.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import app.ironlog.domain.model.ActivityType
import kotlinx.coroutines.flow.Flow

@Dao
interface GpsDao {
    @Insert suspend fun insertActivity(a: GpsActivityEntity): Long

    @Update suspend fun updateActivity(a: GpsActivityEntity)

    /** Run, walk… of the newest finished activity (imports included). */
    @Query("SELECT type FROM gps_activity WHERE status = 'FINISHED' ORDER BY startedAt DESC LIMIT 1")
    suspend fun lastType(): ActivityType?

    @Query("SELECT * FROM gps_activity WHERE id = :id")
    suspend fun getActivity(id: Long): GpsActivityEntity?

    @Query("SELECT * FROM gps_activity WHERE id = :id")
    fun observeActivity(id: Long): Flow<GpsActivityEntity?>

    @Query("SELECT * FROM gps_activity WHERE status = 'FINISHED' ORDER BY startedAt DESC")
    fun observeFinished(): Flow<List<GpsActivityEntity>>

    @Query("SELECT * FROM gps_activity WHERE status = 'FINISHED' ORDER BY startedAt DESC")
    suspend fun finished(): List<GpsActivityEntity>

    /** At most one (enforced in RunRepository): a run being recorded, paused, or interrupted by a process death. */
    @Query("SELECT * FROM gps_activity WHERE status IN ('RECORDING', 'PAUSED') ORDER BY startedAt DESC LIMIT 1")
    suspend fun unfinished(): GpsActivityEntity?

    @Query("SELECT * FROM gps_activity WHERE status IN ('RECORDING', 'PAUSED') ORDER BY startedAt DESC LIMIT 1")
    fun observeUnfinished(): Flow<GpsActivityEntity?>

    @Query("DELETE FROM gps_activity WHERE id = :id")
    suspend fun deleteActivity(id: Long)

    /** Replace-all import: keeps a run that is being recorded right now (its points and splits go by cascade). */
    @Query("DELETE FROM gps_activity WHERE status NOT IN ('RECORDING', 'PAUSED')")
    suspend fun clearFinishedActivities()

    @Query("SELECT uuid FROM gps_activity")
    suspend fun activityUuids(): List<String>

    @Insert suspend fun insertPoints(points: List<GpsPointEntity>)

    @Query("SELECT * FROM gps_point WHERE activityId = :activityId ORDER BY t, id")
    suspend fun pointsOf(activityId: Long): List<GpsPointEntity>

    @Query("SELECT COUNT(*) FROM gps_point WHERE activityId = :activityId")
    suspend fun pointCount(activityId: Long): Int

    @Insert suspend fun insertSplits(splits: List<GpsSplitEntity>)

    @Query("DELETE FROM gps_split WHERE activityId = :activityId")
    suspend fun deleteSplits(activityId: Long)

    @Query("SELECT * FROM gps_split WHERE activityId = :activityId ORDER BY `index`")
    fun observeSplits(activityId: Long): Flow<List<GpsSplitEntity>>

    @Query("SELECT * FROM gps_split WHERE activityId = :activityId ORDER BY `index`")
    suspend fun splitsOf(activityId: Long): List<GpsSplitEntity>

    @Query("SELECT * FROM gps_activity WHERE importSource = :source AND sourceId = :sourceId LIMIT 1")
    suspend fun bySource(source: String, sourceId: String): GpsActivityEntity?

    @Insert suspend fun insertEfforts(efforts: List<GpsBestEffortEntity>)

    @Query("DELETE FROM gps_best_effort WHERE activityId = :activityId")
    suspend fun deleteEfforts(activityId: Long)

    @Query("SELECT * FROM gps_best_effort WHERE activityId = :activityId ORDER BY distanceM")
    fun observeEfforts(activityId: Long): Flow<List<GpsBestEffortEntity>>

    /** Every effort of a finished run (type RUN), fastest first per distance: running PRs and "new PR" flags. */
    @Query(
        "SELECT e.activityId, a.startedAt, a.zoneId, e.distanceM, e.durationSec FROM gps_best_effort e " +
            "JOIN gps_activity a ON a.id = e.activityId WHERE a.type = 'RUN' AND a.status = 'FINISHED' " +
            "ORDER BY e.distanceM, e.durationSec, a.startedAt",
    )
    fun observeRunEfforts(): Flow<List<EffortRow>>

    /** Finished activities of at least 1 km with GPS points but no efforts yet (after the v7 upgrade, a restore, an import). */
    @Query(
        "SELECT id FROM gps_activity a WHERE status = 'FINISHED' AND distanceM >= 1000 " +
            "AND NOT EXISTS (SELECT 1 FROM gps_best_effort e WHERE e.activityId = a.id) " +
            "AND EXISTS (SELECT 1 FROM gps_point p WHERE p.activityId = a.id)",
    )
    suspend fun missingEfforts(): List<Long>

    @Insert suspend fun insertDiag(e: DiagLogEntity)

    @Query("SELECT * FROM diag_log ORDER BY t DESC, id DESC LIMIT 500")
    fun observeDiag(): Flow<List<DiagLogEntity>>

    @Query("DELETE FROM diag_log")
    suspend fun clearDiag()

    @Query("DELETE FROM diag_log WHERE t < :before")
    suspend fun pruneDiag(before: Long)
}

data class EffortRow(val activityId: Long, val startedAt: Long, val zoneId: String, val distanceM: Double, val durationSec: Double)
