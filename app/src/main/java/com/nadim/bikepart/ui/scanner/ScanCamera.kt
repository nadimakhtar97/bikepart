package com.nadim.bikepart.ui.scanner

import com.nadim.bikepart.BuildConfig
import timber.log.Timber
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.CameraState
import androidx.camera.core.TorchState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import com.nadim.bikepart.ui.theme.shopIconPainter as painterResource
import com.nadim.bikepart.R
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Observer
import androidx.lifecycle.LiveData
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.atomic.AtomicBoolean

typealias ScanCameraContent = @Composable (onPayload: (String) -> Unit, onFailure: (String) -> Unit) -> Unit

internal fun shopBarcodeScanner() = BarcodeScanning.getClient(
    BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS).build())

/** Bundled model: no Play services model installation or first-use download. */
@Composable
@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
fun ScanCamera(onPayload: (String) -> Unit, onFailure: (String) -> Unit) {
    val context = LocalContext.current
    val resources by rememberUpdatedState(LocalResources.current)
    val owner = LocalLifecycleOwner.current
    val payload by rememberUpdatedState(onPayload)
    val failure by rememberUpdatedState(onFailure)
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        if (BuildConfig.BUILD_TYPE == "debug") {
            val step = "at=ScanCamera.ScanCamera step=camera_permission"
            if (it) Timber.tag("BikePartScan").d("$step outcome=granted")
            else Timber.tag("BikePartScan").w("$step outcome=blocked reason=denied")
        }
        if (!it) failure(resources.getString(R.string.camera_permission_denied_use_manual_search))
    }
    LaunchedEffect(Unit) { if (!granted) permission.launch(Manifest.permission.CAMERA) }
    if (!granted) return
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var torchEnabled by remember { mutableStateOf(false) }
    val previewView = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize().clipToBounds())
        Canvas(Modifier.align(Alignment.Center).fillMaxWidth(.7f).aspectRatio(1f)) {
            val stroke = 4.dp.toPx()
            val length = size.width * .12f
            val right = size.width - stroke / 2
            val bottom = size.height - stroke / 2
            val left = stroke / 2
            val top = stroke / 2
            listOf(
                Offset(left, top) to Offset(left + length, top), Offset(left, top) to Offset(left, top + length),
                Offset(right, top) to Offset(right - length, top), Offset(right, top) to Offset(right, top + length),
                Offset(left, bottom) to Offset(left + length, bottom), Offset(left, bottom) to Offset(left, bottom - length),
                Offset(right, bottom) to Offset(right - length, bottom), Offset(right, bottom) to Offset(right, bottom - length),
            ).forEach { (start, end) -> drawLine(Color.White, start, end, stroke) }
        }
        boundCamera?.takeIf { it.cameraInfo.hasFlashUnit() }?.let { activeCamera ->
            ScannerTorchToggle(
                checked = torchEnabled,
                onCheckedChange = { activeCamera.cameraControl.enableTorch(it) },
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
            )
        }
        Text(stringResource(R.string.camera_position_barcode), modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp),
            color = Color.White, style = MaterialTheme.typography.bodyLarge)
    }
    DisposableEffect(owner, previewView) {
        val disposed = AtomicBoolean(false)
        val processing = AtomicBoolean(false)
        // CameraX can deliver the same fault for every frame in this binding.
        var cameraReported = false
        var recognitionReported = false
        fun cameraUnavailable() {
            if (BuildConfig.BUILD_TYPE == "debug" && !cameraReported) {
                cameraReported = true
                Timber.tag("BikePartScan").w("at=ScanCamera.ScanCamera step=camera outcome=failed reason=unavailable")
            }
            failure(resources.getString(R.string.camera_unavailable_use_manual_search_or))
        }
        fun recognitionFailed() {
            if (BuildConfig.BUILD_TYPE == "debug" && !recognitionReported) {
                recognitionReported = true
                Timber.tag("BikePartScan").w("at=ScanCamera.ScanCamera step=recognition outcome=failed reason=unknown")
            }
            failure(resources.getString(R.string.recognition_failed_use_manual_search_or))
        }
        val scanner = shopBarcodeScanner()
        val executor = ContextCompat.getMainExecutor(context)
        val future = ProcessCameraProvider.getInstance(context)
        val preview = Preview.Builder().build().apply { surfaceProvider = previewView.surfaceProvider }
        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        var provider: ProcessCameraProvider? = null
        var cameraState: LiveData<CameraState>? = null
        var torchState: LiveData<Int>? = null
        val torchObserver = Observer<Int> { state -> torchEnabled = state == TorchState.ON }
        val observer = Observer<CameraState> { state ->
            if (state.error != null && !disposed.get()) cameraUnavailable()
        }
        analysis.setAnalyzer(executor) { proxy ->
            if (disposed.get() || !processing.compareAndSet(false, true)) { proxy.close(); return@setAnalyzer }
            // CameraX owns the media image until the asynchronous recognizer completes.
            val media = proxy.image
            if (media == null) { processing.set(false); proxy.close(); return@setAnalyzer }
            try {
                scanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
                    .addOnSuccessListener { codes ->
                        if (!disposed.get()) {
                            val values = codes.mapNotNull { it.rawValue }.distinct()
                            if (values.size > 1) failure(resources.getString(R.string.more_than_one_code_is_visible))
                            else values.singleOrNull()?.let { payload(it) }
                        }
                    }
                    .addOnFailureListener { if (!disposed.get()) recognitionFailed() }
                    .addOnCompleteListener { processing.set(false); proxy.close() }
            } catch (_: Exception) {
                processing.set(false); proxy.close()
                if (!disposed.get()) recognitionFailed()
            }
        }
        future.addListener({
            if (!disposed.get()) try {
                provider = future.get()
                val camera = requireNotNull(provider).bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                boundCamera = camera
                if (camera.cameraInfo.hasFlashUnit()) {
                    torchState = camera.cameraInfo.torchState
                    torchState?.observe(owner, torchObserver)
                }
                cameraState = camera.cameraInfo.cameraState
                cameraState?.observe(owner, observer)
            } catch (_: Exception) { if (!disposed.get()) cameraUnavailable() }
        }, executor)
        onDispose {
            disposed.set(true)
            boundCamera = null
            torchEnabled = false
            torchState?.removeObserver(torchObserver)
            cameraState?.removeObserver(observer)
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            scanner.close()
        }
    }
}

@Composable
internal fun ScannerTorchToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    FilledTonalIconToggleButton(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
    ) {
        Icon(
            painterResource(R.drawable.ic_flash),
            contentDescription = stringResource(R.string.camera_flash),
        )
    }
}
