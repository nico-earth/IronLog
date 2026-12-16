package app.ironlog.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.ironlog.R
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton

private val POINTS = listOf(
    R.string.health_notice_doctor,
    R.string.health_notice_training,
    R.string.health_notice_targets,
    R.string.health_notice_food,
    R.string.health_notice_estimates,
    R.string.health_notice_runs,
)

/** The one-time health and safety notice, before anything else on a new install. Accepting it is stored for good. */
@Composable
fun HealthNoticeGate(onAccept: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp)) {
            Text(
                stringResource(R.string.health_notice_title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            NoticeText(Modifier.weight(1f).padding(top = 16.dp))
            BigButton(stringResource(R.string.health_notice_accept), onAccept, Modifier.fillMaxWidth().padding(top = 16.dp))
        }
    }
}

/** The same notice from Settings → About, read-only. */
@Composable
fun HealthNoticeScreen(onBack: () -> Unit) {
    Scaffold(topBar = { BackTopBar(stringResource(R.string.health_notice_title), onBack) }) { padding ->
        NoticeText(Modifier.padding(padding).padding(horizontal = 24.dp, vertical = 8.dp))
    }
}

@Composable
private fun NoticeText(modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.health_notice_intro), style = MaterialTheme.typography.titleMedium)
        POINTS.forEach { id ->
            Row {
                Text("•", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(id), style = MaterialTheme.typography.bodyLarge)
            }
        }
        Text(
            stringResource(R.string.health_notice_warranty),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
