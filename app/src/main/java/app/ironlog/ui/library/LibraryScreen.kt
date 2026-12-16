package app.ironlog.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import app.ironlog.data.repo.ExerciseRepository
import app.ironlog.domain.calc.ExerciseSearch
import app.ironlog.domain.model.Equipment
import app.ironlog.domain.model.ExerciseCategory
import app.ironlog.domain.model.ExerciseInfo
import app.ironlog.domain.model.MuscleGroup
import app.ironlog.ui.components.equipmentIcon
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

enum class LibrarySort(val label: String) { AZ("A–Z"), RECENT("Recent") }

data class LibraryInput(
    val query: String = "",
    val muscles: Set<MuscleGroup> = emptySet(),
    val equipment: Set<Equipment> = emptySet(),
    val categories: Set<ExerciseCategory> = emptySet(),
    val sort: LibrarySort = LibrarySort.AZ,
    val showHidden: Boolean = false,
)

data class LibraryUiState(val input: LibraryInput = LibraryInput(), val rows: List<ExerciseInfo> = emptyList(), val total: Int = 0)

/** Library (SPEC F1.1, S11): search + filters, A–Z or recent. */
@HiltViewModel
class LibraryViewModel @Inject constructor(exercises: ExerciseRepository) : ViewModel() {
    private val input = MutableStateFlow(LibraryInput())

    /**
     * The search text as typed, in Compose snapshot state so the field sees each keystroke at once. The field must
     * read this, not state.input: state lags one search behind, and feeding a stale value back drops or reorders
     * fast keystrokes.
     */
    private val typedQuery = mutableStateOf("")
    val query: String get() = typedQuery.value

    val state: StateFlow<LibraryUiState> = combine(exercises.exercises, exercises.usage(), input) { all, usage, inp ->
        val visible = all.filter { !it.isDeleted && (inp.showHidden || !it.isHidden) }
            .filter { e -> inp.muscles.isEmpty() || e.primaryMuscles.any { it.group in inp.muscles } }
            .filter { inp.equipment.isEmpty() || it.equipment in inp.equipment }
            .filter { inp.categories.isEmpty() || it.category in inp.categories }
        val rows = when {
            inp.query.isNotBlank() -> ExerciseSearch.search(inp.query, visible, usage)
            inp.sort == LibrarySort.RECENT -> visible.sortedWith(
                compareByDescending<ExerciseInfo> {
                    usage[it.id]?.lastUsedAt ?: 0L
                }.thenBy { it.name.lowercase() }
            )
            else -> visible.sortedBy { it.name.lowercase() }
        }
        LibraryUiState(inp, rows, all.count { !it.isDeleted })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    fun setQuery(q: String) {
        typedQuery.value = q
        input.update { it.copy(query = q) }
    }

    fun toggleMuscle(g: MuscleGroup) = input.update { it.copy(muscles = it.muscles.toggle(g)) }

    fun toggleEquipment(e: Equipment) = input.update { it.copy(equipment = it.equipment.toggle(e)) }

    fun toggleCategory(c: ExerciseCategory) = input.update { it.copy(categories = it.categories.toggle(c)) }

    fun setSort(s: LibrarySort) = input.update { it.copy(sort = s) }

    fun toggleHidden() = input.update { it.copy(showHidden = !it.showHidden) }

    private fun <T> Set<T>.toggle(v: T) = if (v in this) this - v else this + v
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(onOpenExercise: (Long) -> Unit, onCreate: () -> Unit, vm: LibraryViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val inp = state.input
    val query = vm.query
    Scaffold(
        topBar = { TopAppBar(title = { Text("Library · ${state.total}") }) },
        floatingActionButton = {
            FloatingActionButton(onClick = onCreate) { Icon(Icons.Default.Add, contentDescription = "Create exercise") }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = query,
                onValueChange = vm::setQuery,
                placeholder = { Text("Search exercises", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = {
                            vm.setQuery("")
                        }) { Icon(Icons.Default.Clear, contentDescription = "Clear") }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LibrarySort.entries.forEach { s ->
                    FilterChip(selected = inp.sort == s, onClick = { vm.setSort(s) }, label = { Text(s.label) })
                }
                FilterChip(selected = inp.showHidden, onClick = vm::toggleHidden, label = { Text("Show hidden") })
                MuscleGroup.entries.filter { it != MuscleGroup.OTHER }.forEach { g ->
                    FilterChip(selected = g in inp.muscles, onClick = { vm.toggleMuscle(g) }, label = { Text(g.label) })
                }
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExerciseCategory.entries.forEach { c ->
                    FilterChip(selected = c in inp.categories, onClick = { vm.toggleCategory(c) }, label = { Text(c.label) })
                }
                Equipment.entries.forEach { e ->
                    FilterChip(selected = e in inp.equipment, onClick = { vm.toggleEquipment(e) }, label = { Text(e.label) })
                }
            }
            LazyColumn(Modifier.weight(1f)) {
                items(state.rows, key = { it.id }) { e ->
                    ExerciseRow(e, onClick = { onOpenExercise(e.id) })
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
fun ExerciseRow(e: ExerciseInfo, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(equipmentIcon(e.equipment), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                e.name + if (e.isHidden) " (hidden)" else "",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                listOf(e.equipment.label, e.primaryMuscles.joinToString(", ") { it.label }).filter { it.isNotEmpty() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (e.isFavorite) Icon(Icons.Default.Star, contentDescription = "Favorite", tint = MaterialTheme.colorScheme.primary)
    }
}
