package app.ironlog.ui.food

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ironlog.data.food.FoodPick
import app.ironlog.data.off.OffProduct
import app.ironlog.domain.calc.FoodTab
import app.ironlog.domain.calc.FoodUnits
import app.ironlog.domain.model.FoodBasis
import app.ironlog.domain.model.FoodRegion
import app.ironlog.domain.model.FoodSettings
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.components.EmptyState
import app.ironlog.ui.components.FitText
import app.ironlog.ui.format.Fmt

/**
 * Full-screen food picker (F-S2). As a page it logs into a meal; inside the recipe and template editors it hands the
 * picked foods back through [onPicks].
 */
@Composable
fun FoodPicker(
    target: PickerTarget,
    onClose: () -> Unit,
    onPicks: (List<FoodPick>) -> Unit = {},
    /** Null inside the editors, where a second recipe editor can't open. */
    onRecipe: ((foodId: Long, copy: Boolean) -> Unit)? = null,
    vm: FoodPickerViewModel = hiltViewModel(),
) {
    val input by vm.input.collectAsStateWithLifecycle()
    LaunchedEffect(target) { vm.open(target, onPicks, onClose) }
    val savedRecipe by vm.messages.savedRecipe.collectAsStateWithLifecycle()
    LaunchedEffect(savedRecipe) { savedRecipe?.takeIf { onRecipe != null }?.let(vm::recipeSaved) }
    if (onRecipe == null) DisposableEffect(Unit) { onDispose { vm.closed() } }
    when (val o = input.overlay) {
        PickerOverlay.Scan -> {
            BackHandler { vm.overlay(null) }
            ScannerScreen(
                input.scan,
                onCode = vm::scanned,
                onClose = { vm.overlay(null) },
                onAgain = vm::scanAgain,
                onCreate = { vm.overlay(PickerOverlay.Form(FoodFormInit(barcode = it))) },
                onLater = vm::lookUpLater,
            )
        }
        is PickerOverlay.Form -> {
            BackHandler { vm.overlay(null) }
            FoodFormScreen(o.init, onBack = { vm.overlay(null) }, onSaved = vm::openAmount)
        }
        is PickerOverlay.Detail -> {
            BackHandler { vm.overlay(null) }
            FoodDetailScreen(o.foodId, onBack = { vm.overlay(null) }, onRecipe = onRecipe)
        }
        null -> Browse(input, vm, onClose, onRecipe)
    }
    input.amount?.let { r ->
        AmountSheet(r, onConfirm = vm::confirmAmount, onDismiss = vm::cancelAmount)
    }
    if (input.quickAdd) {
        val settings by vm.settings.collectAsStateWithLifecycle()
        QuickAddSheet(null, settings.energyUnit, onSave = vm::saveQuickAdd, onDismiss = { vm.quickAdd(false) })
    }
}

@Composable
private fun Browse(input: PickerInput, vm: FoodPickerViewModel, onClose: () -> Unit, onRecipe: ((Long, Boolean) -> Unit)?) {
    val rows by vm.rows.collectAsStateWithLifecycle()
    val templates by vm.templates.collectAsStateWithLifecycle()
    val archived by vm.archivedCount.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val diary = input.target is PickerTarget.Diary
    FoodSnacks(vm.messages, snackbar)
    BackHandler(!diary) { onClose() }
    Scaffold(
        topBar = { BackTopBar((input.target as? PickerTarget.Collect)?.title ?: "Add food", onClose) },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (input.selected.isNotEmpty()) {
                BigButton("Add ${input.selected.size}", vm::addSelected, Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp))
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            SearchRow(input.query, vm)
            val searching = input.query.isNotBlank()
            if (!searching) {
                PrimaryScrollableTabRow(FoodTab.entries.indexOf(input.tab), edgePadding = 8.dp) {
                    FoodTab.entries.forEach { t -> Tab(t == input.tab, { vm.tab(t) }, text = { FitText(t.label) }) }
                }
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                if (!searching) {
                    if (diary && input.tab == FoodTab.RECENT) {
                        item { ActionRow(Icons.Default.Add, "Quick add calories") { vm.quickAdd(true) } }
                    }
                    if (input.tab == FoodTab.MINE) {
                        item { ActionRow(Icons.Default.Add, "New food") { vm.overlay(PickerOverlay.Form(FoodFormInit())) } }
                    }
                    if (input.tab == FoodTab.RECIPES && onRecipe != null) {
                        item { ActionRow(Icons.Default.Add, "New recipe") { onRecipe(0, false) } }
                    }
                    if (input.tab == FoodTab.TEMPLATES) {
                        val sorted = templates.forSlot(input.slotId)
                        if (sorted.isEmpty()) item { EmptyState("No templates yet", "Save one from a meal's ⋮ menu on the diary.") }
                        items(sorted, key = { it.template.id }) { t ->
                            FoodRow(t.template.name, Fmt.count(t.items.size, "food")) { vm.applyTemplate(t) }
                        }
                    } else if (rows.isEmpty() && !input.archived) {
                        item { EmptyTab(input.tab) }
                    }
                }
                items(rows, key = { it.id }) { r -> PickerRow(r, input, settings, vm) }
                if (!searching && input.tab == FoodTab.RECIPES && (archived > 0 || input.archived)) {
                    item {
                        TextButton({ vm.archived(!input.archived) }, Modifier.padding(horizontal = 4.dp).heightIn(min = 48.dp)) {
                            Text(if (input.archived) "Back to my recipes" else "Show archived ($archived)")
                        }
                    }
                }
                if (searching) online(input, settings, rows.isEmpty(), vm)
            }
        }
    }
}

@Composable
private fun SearchRow(query: String, vm: FoodPickerViewModel) {
    val focus = LocalFocusManager.current
    Row(
        Modifier.fillMaxWidth().padding(12.dp, 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            query,
            vm::query,
            placeholder = { Text("Search foods", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { vm.query("") }) { Icon(Icons.Default.Close, contentDescription = "Clear search") }
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                focus.clearFocus()
                vm.searchOnline()
            }),
            modifier = Modifier.weight(1f),
        )
        Button(onClick = {
            vm.overlay(PickerOverlay.Scan)
        }, modifier = Modifier.heightIn(min = 64.dp), contentPadding = PaddingValues(14.dp)) {
            Icon(Icons.Default.QrCodeScanner, contentDescription = null)
            Spacer(Modifier.size(6.dp))
            Text("Scan")
        }
    }
}

@Composable
private fun PickerRow(r: PickerFood, input: PickerInput, s: FoodSettings, vm: FoodPickerViewModel) {
    val picked = input.selected[r.id]
    val amount = picked?.let { "adds ${FoodUnits.amountText(it, r.detail.measureLabel(it.measureId), s.measureSystem)} · tap to change" }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { vm.tap(r) }.padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(picked != null, { vm.toggle(r) }, Modifier.size(52.dp))
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(r.detail.food.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                amount ?: r.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (amount != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = { vm.overlay(PickerOverlay.Detail(r.id)) }) {
            Icon(Icons.Outlined.Info, contentDescription = "Details of ${r.detail.food.name}")
        }
    }
    HorizontalDivider()
}

/** Open Food Facts below the local results, then "Create". */
private fun LazyListScope.online(input: PickerInput, s: FoodSettings, noLocal: Boolean, vm: FoodPickerViewModel) {
    val q = input.query.trim()
    if (noLocal) {
        item {
            Text("Nothing on this phone matches.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    when (val o = input.online) {
        OnlineState.Idle -> if (s.onlineLookups) {
            item { ActionRow(Icons.Default.Cloud, "Search Open Food Facts for “$q”") { vm.searchOnline() } }
            item { RegionSwitch(s.region, vm::switchRegion) }
        }
        OnlineState.Loading -> item {
            Row(
                Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(Modifier.size(24.dp))
                Text("Asking Open Food Facts…")
            }
        }
        is OnlineState.Message -> item {
            Text(o.text, Modifier.padding(16.dp))
            ActionRow(Icons.Default.Cloud, "Try again") { vm.searchOnline() }
        }
        is OnlineState.Results -> {
            item {
                Text(
                    "Open Food Facts · ${if (o.worldwide) "worldwide" else s.region.inText()}" +
                        if (o.products.isEmpty()) ": nothing found" else "",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 4.dp),
                )
                if (!o.worldwide) RegionSwitch(s.region, vm::switchRegion)
            }
            itemsIndexed(o.products) { _, p -> FoodRow(p.name, p.subtitle(s)) { vm.pickOnline(p) } }
            if (!o.worldwide) item { ActionRow(Icons.Default.Cloud, "More results worldwide") { vm.searchOnline(worldwide = true) } }
        }
    }
    item { ActionRow(Icons.Default.Add, "Create food “$q”") { vm.overlay(PickerOverlay.Form(FoodFormInit(name = q))) } }
}

@Composable
private fun RegionSwitch(region: FoodRegion, onSwitch: () -> Unit) {
    TextButton(onSwitch, Modifier.padding(horizontal = 4.dp).heightIn(min = 48.dp)) {
        Text("Searching ${region.inText()} · switch to ${region.other().label}")
    }
}

private fun FoodRegion.inText() = if (this == FoodRegion.US) "US products" else "products sold in $label"

private fun OffProduct.subtitle(s: FoodSettings): String {
    val per = if (basis == FoodBasis.PER_100G) "100 g" else "100 ml"
    val values = if (isUsable) "${FoodFmt.short(per100, s.energyUnit)} per $per" else "label incomplete, you fill in the rest"
    return listOfNotNull(brand, quantity, values).joinToString(" · ")
}

@Composable
private fun FoodRow(title: String, subtitle: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
    }
    HorizontalDivider()
}

@Composable
internal fun ActionRow(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text(text, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium, maxLines = 2)
    }
}

@Composable
private fun EmptyTab(tab: FoodTab) {
    val text = when (tab) {
        FoodTab.RECENT -> "Nothing logged yet. Search or scan your first food."
        FoodTab.FREQUENT -> "No foods in the last 90 days yet."
        FoodTab.FAVOURITES -> "No favourites yet. Open a food's ⓘ and tap the star."
        FoodTab.RECIPES -> "No recipes yet. Add the ingredients and how many portions it makes, then log a portion of it in any meal."
        FoodTab.MINE -> "No foods of your own yet."
        FoodTab.TEMPLATES -> ""
    }
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
}
