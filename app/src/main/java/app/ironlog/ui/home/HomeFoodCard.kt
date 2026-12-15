package app.ironlog.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.db.MealSlotEntity
import app.ironlog.data.db.NutritionDao
import app.ironlog.data.db.NutritionTargetEntity
import app.ironlog.data.food.DiaryRepository
import app.ironlog.data.food.TargetRepository
import app.ironlog.data.food.UsualLog
import app.ironlog.data.food.nutrients
import app.ironlog.domain.calc.Nutrients
import app.ironlog.domain.model.EnergyUnit
import app.ironlog.ui.food.FoodFmt
import app.ironlog.ui.food.FoodMessages
import java.time.LocalDate
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeFoodState(
    val date: LocalDate,
    val total: Nutrients,
    val target: NutritionTargetEntity?,
    /** The meal that comes next: after the last one logged today, else the first. */
    val next: MealSlotEntity?,
    /** The next empty meal with a usual. */
    val usual: Pair<MealSlotEntity, UsualLog>?,
)

/** Home's food card (N8.2). */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HomeFoodViewModel @Inject constructor(
    dao: NutritionDao,
    private val diary: DiaryRepository,
    targets: TargetRepository,
    val messages: FoodMessages,
) : ViewModel() {
    private val date = MutableStateFlow(diary.today())

    val state: StateFlow<HomeFoodState?> = date.flatMapLatest { d ->
        combine(dao.observeDay("$d"), targets.on(d), diary.activeSlots, diary.usual(d)) { logs, target, unsorted, usual ->
            val slots = unsorted.sortedBy { it.sortOrder }
            val last = slots.indexOfLast { s -> logs.any { it.mealSlotId == s.id } }
            val ahead = slots.drop(last + 1)
            HomeFoodState(
                d,
                logs.fold(Nutrients()) { acc, l -> acc + l.nutrients() },
                target?.target,
                ahead.firstOrNull() ?: slots.lastOrNull(),
                // Not a breakfast that was skipped once lunch is logged.
                ahead.firstNotNullOfOrNull { s -> usual[s.id]?.let { s to it } },
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** After midnight the card starts the new day. */
    fun resumed() {
        date.value = diary.today()
    }

    fun logUsual(s: HomeFoodState) {
        val (slot, usual) = s.usual ?: return
        viewModelScope.launch {
            val ids = diary.logUsual(usual, s.date, slot.id)
            messages.show("Usual ${slot.name.lowercase()} logged", "Undo") { diary.delete(ids) }
        }
    }
}

@Composable
fun HomeFoodCard(vm: HomeFoodViewModel, energy: EnergyUnit, onOpen: () -> Unit, onScan: (slotId: Long, date: LocalDate) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        vm.resumed()
        onPauseOrDispose {}
    }
    val s = state ?: return
    Card(Modifier.fillMaxWidth().padding(16.dp, 8.dp).clickable(onClickLabel = "Open the Food tab", onClick = onOpen)) {
        Column(Modifier.padding(16.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column {
                Text("Food today", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val protein = "${s.total.proteinG.roundToInt()}${s.target?.let { " / ${it.proteinG.roundToInt()}" }.orEmpty()} g protein"
                Text("${FoodFmt.ofTarget(s.total.kcal, s.target?.kcal, energy)} · $protein", style = MaterialTheme.typography.titleMedium)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                s.usual?.let { (slot, u) ->
                    Button(onClick = { vm.logUsual(s) }, modifier = Modifier.weight(2f).heightIn(min = 56.dp)) {
                        Text("Log usual ${slot.name.lowercase()}\n${FoodFmt.energy(u.values.kcal, energy)}", textAlign = TextAlign.Center)
                    }
                }
                s.next?.let { slot ->
                    OutlinedButton(onClick = { onScan(slot.id, s.date) }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                        Text("Scan")
                    }
                }
            }
        }
    }
}
