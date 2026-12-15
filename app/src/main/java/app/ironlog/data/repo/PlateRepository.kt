package app.ironlog.data.repo

import app.ironlog.data.db.BarEntity
import app.ironlog.data.db.PlateDao
import app.ironlog.data.db.PlateEntity
import app.ironlog.domain.calc.PlateCalculator
import app.ironlog.domain.calc.PlateResult
import app.ironlog.domain.calc.PlateSpec
import app.ironlog.domain.model.WeightUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/** Plate inventory and bars, each in its nominal unit (SPEC §5.5, F11). */
@Singleton
class PlateRepository @Inject constructor(private val dao: PlateDao) {
    val plates: Flow<List<PlateEntity>> = dao.observePlates()
    val bars: Flow<List<BarEntity>> = dao.observeBars()

    suspend fun addPlate(weight: Double, unit: WeightUnit, pairs: Int) = dao.insertPlates(
        listOf(PlateEntity(weight = weight, nominalUnit = unit, pairs = pairs))
    )

    suspend fun updatePlate(plate: PlateEntity) = dao.updatePlate(plate)

    suspend fun deletePlate(id: Long) = dao.deletePlate(id)

    suspend fun addBar(name: String, weight: Double, unit: WeightUnit) = dao.insertBars(
        listOf(BarEntity(name = name, weight = weight, nominalUnit = unit))
    )

    suspend fun updateBar(bar: BarEntity) = dao.updateBar(bar)

    suspend fun deleteBar(id: Long) = dao.deleteBar(id)

    companion object {
        /** Calculator in the plates' unit: only plates/bars of [unit] are used, so 45 lb stays 45 lb. */
        fun calculate(target: Double, bar: BarEntity, plates: List<PlateEntity>, unit: WeightUnit): PlateResult =
            PlateCalculator.calculate(target, bar.weight, plates.filter { it.nominalUnit == unit }.map { PlateSpec(it.weight, it.pairs) })
    }
}
