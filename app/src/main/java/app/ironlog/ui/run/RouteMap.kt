package app.ironlog.ui.run

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.ironlog.domain.calc.TrackPoint
import kotlin.math.cos
import kotlin.math.max
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point

/** Free OpenStreetMap-based vector tiles (SPEC §3.2, decision 4): no key, attribution shown by MapLibre. */
private const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
private const val SOURCE = "route"
private const val FOLLOW_ZOOM = 16.0
private const val FIT_PADDING = 64

/**
 * Route on a map (S17, S18). With [tiles] off, or when the style can't load (offline, airplane mode: M3 #5),
 * the route is drawn on a blank background instead. [follow]: keep the camera on the latest point (live run);
 * otherwise fit the whole route (summary).
 */
@Composable
fun RouteMap(points: List<TrackPoint>, tiles: Boolean, follow: Boolean, modifier: Modifier = Modifier) {
    var failed by remember { mutableStateOf(false) }
    if (!tiles || failed) {
        RouteCanvas(points, modifier.background(MaterialTheme.colorScheme.surfaceContainerLow))
        return
    }
    val context = LocalContext.current
    val routeColor = MaterialTheme.colorScheme.primary.toArgb()
    val holder = remember { MapHolder() }
    val mapView = remember {
        MapView(context).apply {
            onCreate(null)
            addOnDidFailLoadingMapListener { failed = true }
            getMapAsync { map ->
                map.uiSettings.isRotateGesturesEnabled = false
                map.uiSettings.isTiltGesturesEnabled = false
                map.setStyle(Style.Builder().fromUri(STYLE_URL)) { style ->
                    style.addSource(GeoJsonSource(SOURCE))
                    style.addLayer(
                        LineLayer("route-line", SOURCE).withProperties(
                            PropertyFactory.lineColor(routeColor),
                            PropertyFactory.lineWidth(5f),
                            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                        ),
                    )
                    holder.map = map
                    holder.style = style
                    holder.update(holder.pending, follow)
                }
            }
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStart()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onResume()
        onDispose {
            lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }
    LaunchedEffect(points) { holder.update(points, follow) }
    Box(modifier) { AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize()) }
}

private class MapHolder {
    var map: MapLibreMap? = null
    var style: Style? = null
    var pending: List<TrackPoint> = emptyList()
    private var fitted = false

    fun update(points: List<TrackPoint>, follow: Boolean) {
        pending = points
        val style = style ?: return
        val map = map ?: return
        val lines = points.groupBy { it.segment }.values.filter { it.size >= 2 }
            .map { seg -> LineString.fromLngLats(seg.map { Point.fromLngLat(it.lon, it.lat) }) }
        style.getSourceAs<GeoJsonSource>(SOURCE)?.setGeoJson(MultiLineString.fromLineStrings(lines))
        val last = points.lastOrNull() ?: return
        if (follow) {
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(last.lat, last.lon), FOLLOW_ZOOM))
        } else if (!fitted && points.size >= 2) {
            fitted = true
            val bounds = LatLngBounds.Builder().includes(points.map { LatLng(it.lat, it.lon) }).build()
            map.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, FIT_PADDING))
        }
    }
}

/**
 * Offline route drawing (and the History thumbnail): equirectangular projection fitted to the box, one path
 * per pause segment, green start and red end dots.
 */
@Composable
fun RouteCanvas(points: List<TrackPoint>, modifier: Modifier = Modifier, strokeDp: Float = 4f) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        if (points.size < 2) return@Canvas
        val k = cos(Math.toRadians(points.first().lat))
        val xs = points.map { it.lon * k }
        val ys = points.map { it.lat }
        val minX = xs.min()
        val maxX = xs.max()
        val minY = ys.min()
        val maxY = ys.max()
        val pad = strokeDp.dp.toPx() * 2
        val scale = minOf((size.width - 2 * pad) / max(maxX - minX, 1e-9), (size.height - 2 * pad) / max(maxY - minY, 1e-9))
        val offX = (size.width - (maxX - minX) * scale) / 2
        val offY = (size.height - (maxY - minY) * scale) / 2
        fun at(i: Int) = Offset((offX + (xs[i] - minX) * scale).toFloat(), (size.height - offY - (ys[i] - minY) * scale).toFloat())
        var i = 0
        while (i < points.size) {
            val seg = points[i].segment
            val path = Path().apply { at(i).let { moveTo(it.x, it.y) } }
            var j = i + 1
            while (j < points.size && points[j].segment == seg) {
                at(j).let { path.lineTo(it.x, it.y) }
                j++
            }
            drawPath(path, color, style = Stroke(width = strokeDp.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            i = j
        }
        drawCircle(Color(START_GREEN), radius = strokeDp.dp.toPx() * 1.4f, center = at(0))
        drawCircle(Color(END_RED), radius = strokeDp.dp.toPx() * 1.4f, center = at(points.lastIndex))
    }
}

private val START_GREEN = AndroidColor.rgb(67, 160, 71)
private val END_RED = AndroidColor.rgb(229, 57, 53)
