package app.ironlog.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.Zoom
import com.patrykandpatrick.vico.compose.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.compose.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianChartModel
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianLayerRangeProvider
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianValueFormatter
import com.patrykandpatrick.vico.compose.cartesian.data.ColumnCartesianLayerModel
import com.patrykandpatrick.vico.compose.cartesian.data.LineCartesianLayerModel
import com.patrykandpatrick.vico.compose.cartesian.decoration.HorizontalLine
import com.patrykandpatrick.vico.compose.cartesian.layer.ColumnCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.layer.LineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberColumnCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLine
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.marker.CartesianMarker
import com.patrykandpatrick.vico.compose.cartesian.marker.ColumnCartesianLayerMarkerTarget
import com.patrykandpatrick.vico.compose.cartesian.marker.DefaultCartesianMarker
import com.patrykandpatrick.vico.compose.cartesian.marker.LineCartesianLayerMarkerTarget
import com.patrykandpatrick.vico.compose.cartesian.marker.rememberDefaultCartesianMarker
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoScrollState
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoZoomState
import com.patrykandpatrick.vico.compose.common.DashedShape
import com.patrykandpatrick.vico.compose.common.Fill
import com.patrykandpatrick.vico.compose.common.Insets
import com.patrykandpatrick.vico.compose.common.ProvideVicoTheme
import com.patrykandpatrick.vico.compose.common.component.rememberLineComponent
import com.patrykandpatrick.vico.compose.common.component.rememberShapeComponent
import com.patrykandpatrick.vico.compose.common.component.rememberTextComponent
import com.patrykandpatrick.vico.compose.m3.common.rememberM3VicoTheme
import app.ironlog.domain.calc.ChartScale
import kotlin.math.max

/**
 * Thin wrappers over Vico (SPEC §3.2 charts). x is the point index (one point per session / week / day),
 * so labels come from [xLabel]; y is already in the display unit. Charts fit the width (no scroll or
 * zoom: they live inside scrolling screens) and show the value of the tapped point.
 */
private const val X_LABELS = 4
private const val Y_LABELS = 5
private const val RANGE_PAD = 0.05
private const val DENSE_POINTS = 60

/** More columns than this (a chart of days) get narrow gaps, so they stay wide enough to see. */
private const val DENSE_COLUMNS = 14

/** Main series plus an optional dashed one (e.g. a moving average) on the same x indices. */
@Composable
fun LineChart(
    values: List<Double>,
    xLabel: (Int) -> String,
    yLabel: (Double) -> String,
    modifier: Modifier = Modifier.fillMaxWidth().height(200.dp),
    dashed: List<Double>? = null,
    /** Thin straight line (a goal) next to [dashed]; null where it doesn't apply. */
    goal: List<Double?>? = null,
    startAtZero: Boolean = false,
) {
    if (values.isEmpty()) return
    val model = remember(values, dashed, goal) {
        CartesianChartModel(
            LineCartesianLayerModel.build {
                series(values.indices.toList(), values)
                if (dashed != null && dashed.size == values.size) series(values.indices.toList(), dashed)
                if (goal != null) {
                    val known = goal.indices.filter { goal[it] != null }
                    series(known, known.map { goal[it]!! })
                }
            },
        )
    }
    val primary = MaterialTheme.colorScheme.primary
    val second = MaterialTheme.colorScheme.tertiary
    val main = LineCartesianLayer.rememberLine(
        fill = remember(primary) { LineCartesianLayer.LineFill.single(Fill(primary)) },
        // Dots only while they stay readable; dense series (e.g. a year of weigh-ins) are drawn as a line.
        pointProvider = if (values.size <= DENSE_POINTS) {
            LineCartesianLayer.PointProvider.single(
                LineCartesianLayer.Point(rememberShapeComponent(Fill(primary), CircleShape), 6.dp),
            )
        } else {
            null
        },
    )
    val avg = LineCartesianLayer.rememberLine(
        fill = remember(second) { LineCartesianLayer.LineFill.single(Fill(second)) },
        stroke = LineCartesianLayer.LineStroke.Dashed(thickness = 2.dp),
    )
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val goalLine = LineCartesianLayer.rememberLine(
        fill = remember(quiet) { LineCartesianLayer.LineFill.single(Fill(quiet)) },
        stroke = LineCartesianLayer.LineStroke.Continuous(thickness = 1.dp),
    )
    val all = values + dashed.orEmpty() + goal.orEmpty().filterNotNull()
    val lo = all.min()
    val hi = all.max()
    val pad = max((hi - lo) * RANGE_PAD, 1.0)
    val range = remember(lo, hi, startAtZero) {
        CartesianLayerRangeProvider.fixed(minY = if (startAtZero) 0.0 else (lo - pad).coerceAtLeast(0.0), maxY = hi + pad)
    }
    Themed {
        CartesianChartHost(
            chart = rememberCartesianChart(
                rememberLineCartesianLayer(
                    lineProvider = LineCartesianLayer.LineProvider.series(listOf(main, avg, goalLine)),
                    pointSpacing = 8.dp,
                    rangeProvider = range,
                ),
                startAxis = startAxis(yLabel),
                bottomAxis = bottomAxis(values.size, xLabel),
                marker = marker { target ->
                    val y = (target as? LineCartesianLayerMarkerTarget)?.points?.firstOrNull()?.entry?.y
                    y?.let { "${xLabel(target.x.toInt())}: ${yLabel(it)}" }
                },
            ),
            model = model,
            // Own layer: scrolling the screen moves the recorded drawing instead of re-running Vico's draw pass.
            modifier = modifier.graphicsLayer(),
            scrollState = rememberVicoScrollState(scrollEnabled = false),
            zoomState = rememberVicoZoomState(
                zoomEnabled = false,
                initialZoom = Zoom.Content,
                minZoom = Zoom.Content,
                maxZoom = Zoom.Content
            ),
        )
    }
}

@Composable
fun ColumnChart(
    values: List<Double>,
    xLabel: (Int) -> String,
    yLabel: (Double) -> String,
    modifier: Modifier = Modifier.fillMaxWidth().height(180.dp),
    /** Dashed line across the chart (a target). */
    reference: Double? = null,
    /** Text for the tapped column; [yLabel] of its value by default. */
    markerLabel: ((Int) -> String)? = null,
) {
    if (values.isEmpty()) return
    val model = remember(values) { CartesianChartModel(ColumnCartesianLayerModel.build { series(values.indices.toList(), values) }) }
    val primary = MaterialTheme.colorScheme.primary
    val dense = values.size > DENSE_COLUMNS
    val radius = if (dense) 1.dp else 4.dp
    val column = rememberLineComponent(Fill(primary), thickness = 14.dp, shape = RoundedCornerShape(topStart = radius, topEnd = radius))
    val top = max(values.max(), reference ?: 0.0) * (1 + RANGE_PAD)
    // Counts and volumes start at 1; nutrients can be tiny (0.9 mg of copper) and get round axis steps.
    val maxY = if (markerLabel != null) ChartScale.top(top, Y_LABELS - 1) else max(top, 1.0)
    val line = rememberLineComponent(
        Fill(MaterialTheme.colorScheme.onSurfaceVariant),
        thickness = 2.dp,
        shape = DashedShape(RectangleShape, dashLength = 6.dp, gapLength = 4.dp),
    )
    val decorations = remember(reference, line) { listOfNotNull(reference?.let { r -> HorizontalLine(y = { r }, line = line) }) }
    Themed {
        CartesianChartHost(
            chart = rememberCartesianChart(
                rememberColumnCartesianLayer(
                    columnProvider = ColumnCartesianLayer.ColumnProvider.series(column),
                    columnCollectionSpacing = if (dense) 5.dp else 32.dp,
                    rangeProvider = remember(maxY) { CartesianLayerRangeProvider.fixed(minY = 0.0, maxY = maxY) },
                ),
                startAxis = startAxis(yLabel),
                bottomAxis = bottomAxis(values.size, xLabel, dense),
                marker = marker { target ->
                    val y = (target as? ColumnCartesianLayerMarkerTarget)?.columns?.firstOrNull()?.entry?.y
                    val i = target.x.toInt()
                    y?.let { "${xLabel(i)}: ${markerLabel?.invoke(i) ?: yLabel(it)}" }
                },
                decorations = decorations,
            ),
            model = model,
            // Own layer: scrolling the screen moves the recorded drawing instead of re-running Vico's draw pass.
            modifier = modifier.graphicsLayer(),
            scrollState = rememberVicoScrollState(scrollEnabled = false),
            zoomState = rememberVicoZoomState(
                zoomEnabled = false,
                initialZoom = Zoom.Content,
                minZoom = Zoom.Content,
                maxZoom = Zoom.Content
            ),
        )
    }
}

@Composable
private fun Themed(content: @Composable () -> Unit) = ProvideVicoTheme(rememberM3VicoTheme(), content)

@Composable
private fun startAxis(yLabel: (Double) -> String) = VerticalAxis.rememberStart(
    label = rememberTextComponent(TextStyle(color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)),
    valueFormatter = remember(yLabel) { CartesianValueFormatter { _, v, _ -> yLabel(v).ifBlank { " " } } },
    itemPlacer = remember { VerticalAxis.ItemPlacer.count({ Y_LABELS }) },
)

@Composable
private fun bottomAxis(count: Int, xLabel: (Int) -> String, dense: Boolean = false) = HorizontalAxis.rememberBottom(
    label = rememberTextComponent(TextStyle(color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)),
    valueFormatter = remember(xLabel) { CartesianValueFormatter { _, v, _ -> xLabel(v.toInt()).ifBlank { " " } } },
    itemPlacer = remember(count, dense) {
        val spacing = max(1, (count + X_LABELS - 1) / X_LABELS)
        if (dense) {
            // Labels away from the edges: room kept for a first label would push the last column (today) out of view.
            HorizontalAxis.ItemPlacer.aligned(spacing = { spacing }, offset = { spacing / 3 }, addExtremeLabelPadding = false)
        } else {
            HorizontalAxis.ItemPlacer.aligned(spacing = { spacing })
        }
    },
    guideline = null,
)

@Composable
private fun marker(text: (CartesianMarker.Target) -> String?): CartesianMarker = rememberDefaultCartesianMarker(
    label = rememberTextComponent(
        style = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp),
        padding = Insets(8.dp, 4.dp, 8.dp, 4.dp),
        background = rememberShapeComponent(Fill(MaterialTheme.colorScheme.surfaceContainerHighest), RoundedCornerShape(6.dp)),
    ),
    valueFormatter = remember(text) { DefaultCartesianMarker.ValueFormatter { _, targets -> targets.firstOrNull()?.let(text) ?: " " } },
    guideline = rememberLineComponent(Fill(MaterialTheme.colorScheme.outline), thickness = 1.dp),
)
