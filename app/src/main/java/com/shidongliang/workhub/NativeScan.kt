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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Brush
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

/** 原生扫码层（上汽/鸿讯共用）：先二维码，再条码，最后 OCR 钢印（两帧一致 + 校验位）。
 *  只识别车架号（1.5.18）：非 VIN 二维码/条形码忽略继续扫，同帧有 VIN 码仍认 VIN。 */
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
    var hint by remember { mutableStateOf("") }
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
    // 只初始+点击对焦，持续AF由相机默认，定时重对焦会来回糊焦

    Box(Modifier.fillMaxSize().background(Color.Black).zIndex(10f)) {
        if (hasPermission) {
            AndroidView(factory = { ctx ->
                val previewView = PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE; scaleType = PreviewView.ScaleType.FILL_CENTER; setBackgroundColor(android.graphics.Color.BLACK); alpha = 0f }
                previewRef[0] = previewView
                // 点击对焦
                previewView.setOnTouchListener { _, ev ->
                    if (ev.action == android.view.MotionEvent.ACTION_UP) focusAt(ev.x, ev.y)
                    true
                }
                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                providerFuture.addListener({
                    val provider = providerFuture.get()
                    val preview = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(CamSize(1280,720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()).build()
                        .also { it.setSurfaceProvider(previewView.surfaceProvider) }
                    val analysis = ImageAnalysis.Builder().setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(CamSize(1280,720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    // 顺序：1 二维码（QR/DataMatrix） 2 条码（Code128/Code39） 3 OCR
                    val qrScanner = BarcodeScanning.getClient(
                        BarcodeScannerOptions.Builder().setBarcodeFormats(
                            Barcode.FORMAT_QR_CODE, Barcode.FORMAT_DATA_MATRIX).build())
                    val barcodeScanner = BarcodeScanning.getClient(
                        BarcodeScannerOptions.Builder().setBarcodeFormats(
                            Barcode.FORMAT_CODE_128, Barcode.FORMAT_CODE_39).build())
                    val ocr = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    var lastOcr: String? = null
                    var lastOcrAt = 0L
                    var lastOcrRunAt = 0L
                    analysis.setAnalyzer(Executors.newSingleThreadExecutor()) { proxy ->
                        val media = proxy.image
                        if (media == null || done.get()) { proxy.close(); return@setAnalyzer }
                        val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                        fun accept(codes: List<Barcode>): Boolean {
                            for (code in codes) {
                                val vin = code.rawValue?.let { Vin.vinFromScannedCode(it) }
                                if (vin != null &&
                                    done.compareAndSet(false, true)) {
                                    onResult(vin); return true
                                }
                            }
                            return false
                        }
                        fun runOcr() {
                            // 3 OCR 钢印（节流 400ms）
                            val nowMs2 = System.currentTimeMillis()
                            if (nowMs2 - lastOcrRunAt < 400) { proxy.close(); return }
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
                        fun runBarcode() {
                            // 2 条码
                            barcodeScanner.process(image)
                                .addOnSuccessListener { codes ->
                                    if (accept(codes)) proxy.close() else runOcr()
                                }
                                .addOnFailureListener { runOcr() }
                        }
                        // 1 二维码
                        qrScanner.process(image)
                            .addOnSuccessListener { codes ->
                                if (accept(codes)) proxy.close() else runBarcode()
                            }
                            .addOnFailureListener { runBarcode() }
                    }
                    try {
                        provider.unbindAll()
                        cameraRef[0] = provider.bindToLifecycle(
                            lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                        previewView.postDelayed({ previewView.alpha = 1f }, 250)
                        previewView.postDelayed({ focusAt(previewView.width / 2f, previewView.height / 2f) }, 300)
                    } catch (e: Exception) { hint = "相机打开失败：${e.message}" }
                }, ContextCompat.getMainExecutor(ctx))
                previewView
            }, modifier = Modifier.fillMaxSize())
            // 取景框 + 框外模糊暗化（1.5.16）：框内清晰，框外毛玻璃暗层。
            // 性能优先：只画一层静态半透明路径（偶奇填充挖掉取景框），
            // 不做逐帧高斯模糊/截图，低端机不卡；识别区域不变。
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width * 0.94f; val h = w * 0.52f
                val left = (size.width - w) / 2; val top = (size.height - h) / 2
                val outside = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
                    addRoundRect(androidx.compose.ui.geometry.RoundRect(
                        left, top, left + w, top + h, CornerRadius(18f, 18f)))
                }
                // 暗化层 + 轻微竖向渐变，营造模糊毛玻璃感
                drawPath(outside, Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = 0.62f), Color.Black.copy(alpha = 0.52f))))
                // 框外再叠一层极淡白雾，弱化框外细节
                drawPath(outside, Color.White.copy(alpha = 0.06f))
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
        if (hint.isNotEmpty()) {
            Text(hint, color = Color.White, fontSize = 15.sp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 56.dp))
        }
    }
}
