package com.alyssis.meshfiles.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.alyssis.meshfiles.R
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors

/**
 * Preferred scanner: Google Code Scanner. It runs in Google Play services, so the app needs no camera
 * permission for it. If it is unavailable (no Play services, module not installed yet, ...) [onUnavailable]
 * is called and the caller shows [QrScannerDialog] instead. A user who backs out is not an error.
 *
 * Both callbacks run on the main thread.
 */
object GoogleCodeScanner {
    fun start(context: Context, onResult: (String) -> Unit, onUnavailable: () -> Unit) {
        val scanner = try {
            val options = GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build()
            GmsBarcodeScanning.getClient(context, options)
        } catch (e: Throwable) {
            onUnavailable()
            return
        }
        scanner.startScan()
            .addOnSuccessListener { barcode -> onResult(barcode.rawValue.orEmpty()) }
            .addOnFailureListener { e -> if (!isUserCancel(e)) onUnavailable() }
    }

    private fun isUserCancel(e: Exception): Boolean =
        (e as? MlKitException)?.errorCode == MlKitException.CODE_SCANNER_CANCELLED
}

/**
 * Fallback scanner: CameraX preview plus a ZXing decoder on the luminance plane. Asks for the CAMERA
 * permission only when it is shown. [onScanned] returns an error message for a code that is not a
 * pairing link (scanning continues) or null when it was accepted (the scanner closes).
 */
@Composable
fun QrScannerDialog(
    onScanned: (String) -> String?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var denied by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        denied = !ok
    }
    LaunchedEffect(Unit) {
        if (!granted) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    var hint by remember { mutableStateOf<String?>(null) }
    var finished by remember { mutableStateOf(false) }
    val handleText: (String) -> Unit = { text ->
        if (!finished) {
            val error = onScanned(text)
            if (error == null) {
                finished = true
                onDismiss()
            } else {
                hint = context.getString(R.string.mf_qr_not_meshfiles, error)
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            if (granted) {
                CameraPreview(onQr = handleText)
            } else {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        stringResource(
                            if (denied) R.string.mf_qr_camera_needed
                            else R.string.mf_qr_waiting_perm,
                        ),
                        color = Color.White,
                        textAlign = TextAlign.Center,
                    )
                    if (denied) {
                        Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                            Text(stringResource(R.string.mf_allow_camera))
                        }
                        TextButton(onClick = onDismiss) { Text(stringResource(R.string.mf_close)) }
                    }
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(8.dp),
            ) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.mf_close_scanner), tint = Color.White)
            }
            if (granted) {
                Text(
                    hint ?: stringResource(R.string.mf_qr_point_hint),
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp),
                )
            }
        }
    }
}

private class CameraHolder {
    var provider: ProcessCameraProvider? = null
    var disposed = false
}

@Composable
private fun CameraPreview(onQr: (String) -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnQr by rememberUpdatedState(onQr)
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val holder = remember { CameraHolder() }

    DisposableEffect(Unit) {
        onDispose {
            holder.disposed = true
            holder.provider?.unbindAll()
            analysisExecutor.shutdown()
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            val previewView = PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
            val providerFuture = ProcessCameraProvider.getInstance(ctx)
            val mainExecutor = ContextCompat.getMainExecutor(ctx)
            providerFuture.addListener({
                if (holder.disposed) return@addListener
                val provider = providerFuture.get()
                holder.provider = provider
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(previewView.surfaceProvider)
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analysisExecutor, QrAnalyzer { text -> mainExecutor.execute { currentOnQr(text) } })
                runCatching {
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                }
            }, mainExecutor)
            previewView
        },
    )
}

/** Decodes QR codes from the Y (luminance) plane of each camera frame. QR codes are rotation-invariant. */
private class QrAnalyzer(private val onResult: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = QRCodeReader()

    override fun analyze(image: ImageProxy) {
        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val source = PlanarYUVLuminanceSource(
                bytes, plane.rowStride, image.height, 0, 0, image.width, image.height, false,
            )
            val result = reader.decode(BinaryBitmap(HybridBinarizer(source)))
            onResult(result.text)
        } catch (_: Exception) {
            // No QR code in this frame (NotFoundException) or an unreadable one: try the next frame.
        } finally {
            reader.reset()
            image.close()
        }
    }
}
