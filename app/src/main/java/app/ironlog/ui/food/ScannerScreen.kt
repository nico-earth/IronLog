package app.ironlog.ui.food

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.ironlog.ui.components.BackTopBar
import app.ironlog.ui.components.BigButton
import app.ironlog.ui.theme.BigNumberStyle
import java.util.concurrent.Executors
import zxingcpp.BarcodeReader

/** Barcode scanner (F-S3, N3). Decoding happens on the phone; without the camera the digits can be typed. */
@Composable
fun ScannerScreen(
    scan: ScanUi,
    onCode: (code: String, upcE: Boolean) -> Unit,
    onClose: () -> Unit,
    onAgain: () -> Unit = {},
    onCreate: ((String) -> Unit)? = null,
    onLater: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    var typing by remember { mutableStateOf(false) }
    var torch by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            BackTopBar("Scan barcode", onClose) {
                if (granted && !typing) {
                    IconButton(onClick = { torch = !torch }) {
                        Icon(if (torch) Icons.Default.FlashOn else Icons.Default.FlashOff, if (torch) "Torch off" else "Torch on")
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            when {
                scan.message != null -> Problem(scan, onAgain, onCreate, onLater)
                typing -> ManualEntry(scan.busy, onCode = { onCode(it, false) }, onCamera = { typing = false })
                granted -> {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        CameraPreview(torch, paused = scan.busy, onCode)
                        Box(
                            Modifier.fillMaxWidth(0.8f).height(150.dp)
                                .border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(16.dp))
                        )
                        if (scan.busy) CircularProgressIndicator()
                    }
                }
                else -> Permission { ask.launch(Manifest.permission.CAMERA) }
            }
            if (!typing && scan.message == null) {
                OutlinedButton(onClick = { typing = true }, modifier = Modifier.fillMaxWidth().padding(16.dp).height(56.dp)) {
                    Text("Enter barcode")
                }
            }
        }
    }
}

/** One line of rationale, then the system dialog (N3.2). Refusing it leaves the typed barcode. */
@Composable
private fun Permission(onAsk: () -> Unit) {
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("IronLog uses the camera only to read barcodes. Nothing is recorded or sent.", style = MaterialTheme.typography.titleMedium)
        BigButton("Allow camera", onAsk, Modifier.fillMaxWidth())
        Text(
            "If Android no longer asks, turn the camera on in the app's system settings, or type the digits below.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Problem(scan: ScanUi, onAgain: () -> Unit, onCreate: ((String) -> Unit)?, onLater: ((String) -> Unit)?) {
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(scan.message.orEmpty(), style = MaterialTheme.typography.titleMedium)
        val code = scan.barcode
        if (code != null && onCreate != null) BigButton("Create it", { onCreate(code) }, Modifier.fillMaxWidth())
        if (code != null && scan.canRetry && onLater != null) {
            OutlinedButton(onClick = { onLater(code) }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Try lookup later") }
        }
        OutlinedButton(onClick = onAgain, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Scan again") }
    }
}

@Composable
private fun ManualEntry(busy: Boolean, onCode: (String) -> Unit, onCamera: () -> Unit) {
    var digits by remember { mutableStateOf("") }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Type the digits under the barcode", style = MaterialTheme.typography.titleMedium)
        Text(digits.ifEmpty { "–" }, style = BigNumberStyle, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        NumPad(onDigit = { if (digits.length < MAX_DIGITS) digits += it }, onBackspace = { digits = digits.dropLast(1) }, decimal = false)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onCamera, modifier = Modifier.weight(1f).height(64.dp)) { Text("Camera") }
            BigButton(
                if (busy) "Looking…" else "Look up",
                { onCode(digits) },
                Modifier.weight(1f),
                enabled =
                    digits.length >= MIN_DIGITS && !busy
            )
        }
    }
}

private const val MAX_DIGITS = 14
private const val MIN_DIGITS = 8

@Composable
private fun CameraPreview(torch: Boolean, paused: Boolean, onCode: (String, Boolean) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    val preview = remember { PreviewView(context) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    var control by remember { mutableStateOf<CameraControl?>(null) }
    val handle by rememberUpdatedState { code: String, upcE: Boolean ->
        if (!paused) {
            view.performHapticFeedback(CONFIRM)
            onCode(code, upcE)
        }
    }
    DisposableEffect(owner) {
        val future = ProcessCameraProvider.getInstance(context)
        val main = ContextCompat.getMainExecutor(context)
        var provider: ProcessCameraProvider? = null
        var gone = false
        future.addListener({
            if (gone) return@addListener
            // A phone whose camera can't open still has "Enter barcode".
            runCatching {
                val p = future.get()
                provider = p
                val frames = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                frames.setAnalyzer(executor, BarcodeAnalyzer { code, upcE -> main.execute { handle(code, upcE) } })
                val shown = Preview.Builder().build().apply { surfaceProvider = preview.surfaceProvider }
                p.unbindAll()
                control = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, shown, frames).cameraControl
            }
        }, main)
        onDispose {
            gone = true
            provider?.unbindAll()
            executor.shutdown()
        }
    }
    LaunchedEffect(torch, control) { control?.enableTorch(torch) }
    AndroidView({ preview }, Modifier.fillMaxSize())
}

/** CONFIRM exists from Android 11; Android 10 gets the keyboard tap. */
private val CONFIRM =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP

/** Reports a code once, after the same one was read in two frames in a row (N3.1). */
internal class BarcodeAnalyzer(private val onCode: (String, Boolean) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = BarcodeReader(
        BarcodeReader.Options(
            formats = setOf(
                BarcodeReader.Format.EAN_13,
                BarcodeReader.Format.EAN_8,
                BarcodeReader.Format.UPC_A,
                BarcodeReader.Format.UPC_E
            ),
            tryRotate = true,
        ),
    )
    private val stable = StableRead()

    override fun analyze(image: ImageProxy) {
        image.use { frame ->
            val r = reader.read(frame).firstOrNull()
            val text = r?.text ?: return
            if (stable.seen(text)) onCode(text, r.format == BarcodeReader.Format.UPC_E)
        }
    }
}

/** True once per code, on its second read in a row; a misread frame in between starts over. */
internal class StableRead {
    private var last: String? = null
    private var reported: String? = null

    fun seen(code: String): Boolean {
        val stable = code == last && code != reported
        last = code
        if (stable) reported = code
        return stable
    }
}
