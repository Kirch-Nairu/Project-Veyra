package com.kirjane.veyra.scanner

import android.content.Context
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.camera.core.CameraSelector
import androidx.camera.core.Camera
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

fun decodeLuminance(bytes: ByteArray, width: Int, height: Int): String? =
    try {
        MultiFormatReader().apply {
            setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.UPC_E, BarcodeFormat.CODE_128, BarcodeFormat.CODE_39, BarcodeFormat.ITF), DecodeHintType.TRY_HARDER to true))
        }.decodeWithState(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(bytes, width, height, 0, 0, width, height, false)))).text
    } catch (_: ReaderException) { null }

private fun decodeFrame(image: ImageProxy): String? {
    val plane = image.planes[0]
    val buffer = plane.buffer
    val width = image.width
    val height = image.height
    val luminance = ByteArray(width * height)
    for (y in 0 until height) for (x in 0 until width) {
        val index = y * plane.rowStride + x * plane.pixelStride
        if (index >= buffer.limit()) return null
        luminance[y * width + x] = buffer.get(index)
    }
    decodeLuminance(luminance, width, height)?.let { return it }
    if (image.imageInfo.rotationDegrees == 90 || image.imageInfo.rotationDegrees == 270) {
        val rotated = ByteArray(luminance.size)
        for (y in 0 until height) for (x in 0 until width) rotated[x * height + height - y - 1] = luminance[y * width + x]
        return decodeLuminance(rotated, height, width)
    }
    return null
}

@Composable fun BarcodeCamera(onBarcode: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val callback by rememberUpdatedState(onBarcode)
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var torch by remember { mutableStateOf(false) }
    DisposableEffect(lifecycle, previewView) {
        val executor = Executors.newSingleThreadExecutor()
        val stopped = AtomicBoolean(false)
        val accepted = AtomicBoolean(false)
        val future = ProcessCameraProvider.getInstance(context)
        val main = ContextCompat.getMainExecutor(context)
        var provider: ProcessCameraProvider? = null
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        analysis.setAnalyzer(executor) { image ->
            try {
                if (!stopped.get() && !accepted.get()) {
                    decodeFrame(image)?.takeIf(::validIdentifier)?.let { id ->
                        if (accepted.compareAndSet(false, true)) main.execute { if (!stopped.get()) callback(id) }
                    }
                }
            } catch (_: RuntimeException) { /* malformed frame; next frame can recover */ }
            finally { image.close() }
        }
        future.addListener({
            if (!stopped.get()) {
                try {
                    provider = future.get()
                    camera = provider!!.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                } catch (_: Exception) { error = "Camera unavailable. Enter an identifier manually." }
            }
        }, main)
        onDispose {
            stopped.set(true)
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            executor.shutdown()
        }
    }
    Column {
        Box(Modifier.fillMaxWidth().height(240.dp)) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
            if (error != null) Surface { Text(error.orEmpty(), Modifier.padding(16.dp)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onClose) { Text("Close camera") }
            if (camera?.cameraInfo?.hasFlashUnit() == true) OutlinedButton(onClick = {
                torch = !torch; camera?.cameraControl?.enableTorch(torch)
            }) { Text(if (torch) "Torch off" else "Torch on") }
        }
    }
}
