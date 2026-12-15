package app.ironlog.data.backup

import app.ironlog.data.repo.SettingsRepository
import app.ironlog.domain.calc.CsvExport
import app.ironlog.domain.calc.CsvInput
import app.ironlog.domain.calc.CsvUnits
import app.ironlog.domain.calc.FoodCsv
import app.ironlog.domain.calc.Micros
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.calc.Skinfolds
import app.ironlog.domain.model.FoodSource
import app.ironlog.domain.model.FoodUnit
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** CSV export (SPEC F13.3): `ironlog-csv-DATE.zip` with the sheets of [CsvExport] and [FoodCsv], in the user's display units. */
@Singleton
class CsvExporter @Inject constructor(
    private val backup: BackupRepository,
    private val settings: SettingsRepository,
) {
    /** Writes the zip to [out] (closed afterwards). Returns the number of rows in sets.csv. */
    suspend fun write(out: OutputStream): Int {
        val file = backup.export()
        val s = settings.current()
        val units = CsvUnits(s.unitWeight, s.unitBodyWeight, s.unitDistance, s.e1rmFormula)
        val exercises = file.exercises.associate { it.uuid to CsvInput.Exercise(it.name, it.trackingType) }
        val sessions = file.sessions.map { b ->
            CsvInput.Session(
                name = b.name,
                startedAt = b.startedAt,
                endedAt = b.endedAt,
                zoneId = b.zoneId,
                status = b.status,
                exercises = b.exercises.sortedBy { it.sortOrder }.map { e ->
                    CsvInput.SessionExercise(
                        exerciseKey = e.exerciseUuid,
                        skipped = e.skipped,
                        swappedOut = e.isSwappedOut,
                        sets = e.sets.map {
                            CsvInput.Set(
                                it.setIndex, it.setType.label, it.weightKg, it.reps, it.durationSec, it.distanceM, it.rpe,
                                it.calories, it.avgHr, it.maxHr, it.inclinePct, it.level, it.isCompleted, it.notes,
                                it.repsLeft, it.repsRight, it.completedAt, it.weightLeftKg, it.weightRightKg,
                                it.durationLeftSec, it.durationRightSec,
                            )
                        },
                    )
                },
                ownKcal = b.caloriesManual,
            )
        }
        val body = file.bodyMetrics.map {
            CsvInput.Body(it.date, it.type.label, it.type.kind, it.value, it.method?.label, Skinfolds.decode(it.details))
        }
        val runs = file.activities.map {
            CsvInput.Run(
                it.type.label,
                it.startedAt,
                it.zoneId,
                it.distanceM,
                it.movingTimeSec,
                it.elapsedTimeSec,
                it.elevationGainM,
                it.notes,
                it.caloriesManual,
            )
        }
        return withContext(Dispatchers.IO) {
            var setRows = 0
            ZipOutputStream(out.buffered()).use { zip ->
                fun entry(name: String, write: (Appendable) -> Unit) {
                    zip.putNextEntry(ZipEntry(name))
                    val w = OutputStreamWriter(zip, Charsets.UTF_8).buffered()
                    write(w)
                    w.flush() // not close(): the zip stays open for the next entry
                    zip.closeEntry()
                }
                entry(CsvExport.SETS) { setRows = CsvExport.sets(sessions, exercises, units, it) }
                entry(CsvExport.CARDIO) { CsvExport.cardio(sessions, exercises, units, it) }
                entry(CsvExport.BODY) { CsvExport.body(body, units, it) }
                entry(CsvExport.RUNS) { CsvExport.runs(runs, units, it) }
                entry(CsvExport.STEPS) { CsvExport.steps(file.steps.map { d -> d.date to d.steps }, it) }
                file.nutrition?.let { n ->
                    entry(FoodCsv.LOG) { FoodCsv.logs(logs(n), it) }
                    entry(FoodCsv.FOODS) { FoodCsv.foods(foods(n), it) }
                }
            }
            setRows
        }
    }

    private fun logs(n: BNutrition): List<FoodCsv.Log> {
        val slots = n.mealSlots.associateBy { it.uuid }
        return n.logs.map { l ->
            val slot = slots[l.slotUuid]
            FoodCsv.Log(
                date = l.date,
                slot = slot?.name.orEmpty(),
                slotOrder = slot?.sortOrder ?: 0,
                order = l.sortOrder,
                food = l.name,
                brand = l.brand,
                qty = l.enteredQty,
                // The unit's full name ("cup (US)"), so the sheet can't be misread.
                unit = if (l.enteredUnit == FoodUnit.MEASURE) l.measureLabel ?: "serving" else l.enteredUnit.fullLabel(),
                grams = l.amountG,
                ml = l.amountMl,
                values = Nutrients(
                    l.kcal, l.proteinG, l.carbsG, l.fatG, l.fibreG, l.sugarG, l.satFatG, l.saltG, Micros.decode(l.micros),
                ),
                method = l.method.name.lowercase(),
            )
        }
    }

    private fun FoodUnit.fullLabel() = short + (system?.let { s -> " (${s.label.lowercase().replace("us", "US")})" }.orEmpty())

    /** Own foods and recipes; scanned products and the USDA foods aren't the user's data. */
    private fun foods(n: BNutrition): List<FoodCsv.Food> =
        n.foods.filter { it.deletedAt == null && (it.source == FoodSource.CUSTOM || it.source == FoodSource.RECIPE) }.map { f ->
            FoodCsv.Food(
                f.name,
                f.brand,
                f.source.name.lowercase(),
                f.barcode,
                f.basis.label.removePrefix("per "),
                Nutrients(f.kcal, f.proteinG, f.carbsG, f.fatG, f.fibreG, f.sugarG, f.satFatG, f.saltG, Micros.decode(f.micros)),
            )
        }
}
