package com.shidongliang.workhub

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import android.util.Size as CamSize
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.common.Barcode
import androidx.camera.core.FocusMeteringAction
import java.util.concurrent.TimeUnit
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors

/** 原生扫码层（上汽/鸿讯共用）：条码优先立即接受；钢印 OCR 需两帧一致 + 校验位通过。 */
@Composable
fun NativeScanOverlay(onCancel: () -> Unit, onResult: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()) { hasPermission = it }
    LaunchedEffect(Unit) { if (!hasPermission) launcher.launch(Manifest.permission.CAMERA) }
    var torch by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf("对准车架号条码或钢印") }
    val done = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val cameraRef = remember { arrayOfNulls<androidx.camera.core.Camera>(1) }
    val previewRef = remember { arrayOfNulls<PreviewView>(1) }
    fun focusAt(fx: Float, fy: Float) {
        val pv = previewRef[0] ?: return
        val cam = cameraRef[0] ?: return
        try {
            val point = pv.meteringPointFactory.createPoint(fx, fy)
            val action = FocusMeteringAction.Builder(point,
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                .setAutoCancelDuration(3, TimeUnit.SECONDS).build()
            cam.cameraControl.startFocusAndMetering(action)
        } catch (e: Exception) { }
    }
    // 中心点持续自动对焦：每 2 秒重新对焦中心，防糊焦识别慢
    LaunchedEffect(hasPermission) {
        while (hasPermission && !done.get()) {
            val pv = previewRef[0]
            if (pv != null && pv.width > 0) focusAt(pv.width / 2f, pv.height / 2f)
            kotlinx.coroutines.delay(2000)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black).zIndex(10f)) {
        if (hasPermission) {
            AndroidView(factory = { ctx ->
                val previewView = PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE; setBackgroundColor(android.graphics.Color.BLACK) }
                previewRef[0] = previewView
                // 点击对焦
                previewView.setOnTouchListener { _, ev ->
                    if (ev.action == android.view.MotionEvent.ACTION_UP) focusAt(ev.x, ev.y)
                    true
                }
                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                providerFuture.addListener({
                    val provider = providerFuture.get()
                    val preview = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(CamSize(1920,1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()).build()
                        .also { it.setSurfaceProvider(previewView.surfaceProvider) }
                    val analysis = ImageAnalysis.Builder().setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(CamSize(1280,720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    val barcodeScanner = BarcodeScanning.getClient(
                        BarcodeScannerOptions.Builder().setBarcodeFormats(
                            Barcode.FORMAT_QR_CODE, Barcode.FORMAT_CODE_128,
                            Barcode.FORMAT_CODE_39, Barcode.FORMAT_DATA_MATRIX,
                            Barcode.FORMAT_PDF417, Barcode.FORMAT_AZTEC).build())
                    val ocr = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    var lastOcr: String? = null
                    var lastOcrAt = 0L
                    var lastOcrRunAt = 0L
                    analysis.setAnalyzer(Executors.newSingleThreadExecutor()) { proxy ->
                        val media = proxy.image
                        if (media == null || done.get()) { proxy.close(); return@setAnalyzer }
                        val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                        barcodeScanner.process(image)
                            .addOnSuccessListener { codes ->
                                for (code in codes) {
                                    val vin = code.rawValue?.let { Vin.vinInText(it) }
                                    if (vin != null && Vin.incompleteReason(vin) == null &&
                                        done.compareAndSet(false, true)) {
                                        onResult(vin); return@addOnSuccessListener
                                    }
                                }
                                // 条码没有再 OCR 钢印（节流 250ms，条码每帧优先加速）
                                val nowMs2 = System.currentTimeMillis()
                                if (nowMs2 - lastOcrRunAt < 250) { proxy.close(); return@addOnSuccessListener }
                                lastOcrRunAt = nowMs2
                                ocr.process(image)
                                    .addOnSuccessListener { text ->
                                        val match = bestVinInText(text)
                                        if (match != null && match.score >= 15 &&
                                            Vin.incompleteReason(match.vin) == null) {
                                            val now = System.currentTimeMillis()
                                            if (lastOcr == match.vin && now - lastOcrAt < 3000) {
                                                if (done.compareAndSet(false, true)) onResult(match.vin)
                                            } else {
                                                lastOcr = match.vin; lastOcrAt = now
                                                hint = "识别到 ${match.vin}，保持不动确认"
                                            }
                                        }
                                    }
                                    .addOnCompleteListener { proxy.close() }
                            }
                            .addOnFailureListener { proxy.close() }
                    }
                    try {
                        provider.unbindAll()
                        cameraRef[0] = provider.bindToLifecycle(
                            lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                        previewView.post { focusAt(previewView.width / 2f, previewView.height / 2f) }
                    } catch (e: Exception) { hint = "相机打开失败：${e.message}" }
                }, ContextCompat.getMainExecutor(ctx))
                previewView
            }, modifier = Modifier.fillMaxSize())
            // 取景框
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width * 0.94f; val h = w * 0.52f
                val left = (size.width - w) / 2; val top = (size.height - h) / 2
                drawRoundRect(Color.White, Offset(left, top), Size(w, h),
                    CornerRadius(18f, 18f), style = Stroke(3f))
            }
        } else {
            Text("需要相机权限才能扫码", color = Color.White,
                modifier = Modifier.align(Alignment.Center))
        }
        Row(Modifier.align(Alignment.TopCenter).fillMaxWidth()
            .padding(top = 40.dp, start = 16.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCancel) {
                Icon(Icons.Filled.Close, contentDescription = "取消", tint = Color.White)
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = {
                torch = !torch
                cameraRef[0]?.cameraControl?.enableTorch(torch)
            }) {
                Icon(if (torch) Icons.Filled.FlashOn else Icons.Filled.FlashOff,
                    contentDescription = "手电筒", tint = Color.White)
            }
        }
        Text(hint, color = Color.White, fontSize = 15.sp,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 56.dp))
    }
}
