package com.xfergo.app

import android.content.Context
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun QrScannerView(
    modifier: Modifier = Modifier,
    onResult: (String) -> Unit,
    onError: (String) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val controller = androidx.compose.runtime.remember(context) {
        LifecycleCameraController(context).apply {
            cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
            setEnabledUseCases(CameraController.PREVIEW or CameraController.IMAGE_ANALYSIS)
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { viewContext: Context ->
            PreviewView(viewContext).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
                this.controller = controller
            }
        },
        update = { it.controller = controller }
    )
    DisposableEffect(controller, lifecycleOwner) {
        val executor = Executors.newSingleThreadExecutor()
        val completed = AtomicBoolean(false)
        val scanner = BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        )
        controller.setImageAnalysisAnalyzer(executor, ImageAnalysis.Analyzer { proxy ->
            val mediaImage = proxy.image
            if (mediaImage == null || completed.get()) {
                proxy.close()
            } else {
                val image = InputImage.fromMediaImage(mediaImage, proxy.imageInfo.rotationDegrees)
                scanner.process(image)
                    .addOnSuccessListener { codes ->
                        val value = codes.firstOrNull { it.format == Barcode.FORMAT_QR_CODE }?.rawValue
                        if (!value.isNullOrBlank() && completed.compareAndSet(false, true)) {
                            onResult(value)
                        }
                    }
                    .addOnFailureListener { error ->
                        if (completed.compareAndSet(false, true)) onError("QR scan failed: ${error.message ?: "unknown error"}")
                    }
                    .addOnCompleteListener { proxy.close() }
            }
        })
        try {
            controller.bindToLifecycle(lifecycleOwner)
        } catch (error: Exception) {
            onError("Camera could not start: ${error.message ?: "unknown error"}")
        }
        onDispose {
            controller.clearImageAnalysisAnalyzer()
            controller.unbind()
            scanner.close()
            executor.shutdown()
        }
    }
}
