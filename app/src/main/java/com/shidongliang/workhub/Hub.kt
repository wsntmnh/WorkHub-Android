package com.shidongliang.workhub

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.roundToInt

// 仓储工作台安卓版 1.0.1：对齐 iOS 1.6.6 四合一形态。
// 上汽仓储 / 车架号扫码 / 荣威预调表 / 鸿讯物流，模块常驻，左边缘右滑回主页，
// 右侧玻璃快捷条（扫码 + 另外三个软件）。账号密码只存本机加密存储，Ws 自己登录。

data class HubModule(val id: Int, val title: String, val subtitle: String,
                     val icon: ImageVector, val color: Color)

val HUB_MODULES = listOf(
    HubModule(0, "上汽仓储", "荣威，名爵出入库", Icons.Filled.Warehouse, Color(0xFF0E9594)),
    HubModule(1, "车架号扫码", "扫描拍照", Icons.Filled.QrCodeScanner, Color(0xFF2563EB)),
    HubModule(2, "荣威预调表", "腾讯文档预调表", Icons.Filled.TableChart, Color(0xFFF59E0B)),
    HubModule(3, "鸿讯物流", "尚界出入库", Icons.Filled.LocalShipping, Color(0xFF6366F1)),
)

/** 本机加密凭据：AndroidKeyStore AES-GCM，密文存 SharedPreferences，绝不外传。 */
object CredentialVault {
    private const val ALIAS = "workhub-credential-key"
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return gen.generateKey()
    }
    fun save(context: Context, slot: String, user: String, pass: String) {
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val data = cipher.doFinal(JSONObject().put("u", user).put("p", pass).toString().toByteArray())
            context.getSharedPreferences("workhub_vault", Context.MODE_PRIVATE).edit()
                .putString(slot, Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                    Base64.encodeToString(data, Base64.NO_WRAP)).apply()
        } catch (e: Exception) { }
    }
    fun load(context: Context, slot: String): Pair<String, String>? {
        return try {
            val raw = context.getSharedPreferences("workhub_vault", Context.MODE_PRIVATE)
                .getString(slot, null) ?: return null
            val (ivB64, dataB64) = raw.split(":", limit = 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(),
                GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)))
            val obj = JSONObject(String(cipher.doFinal(Base64.decode(dataB64, Base64.NO_WRAP))))
            obj.getString("u") to obj.getString("p")
        } catch (e: Exception) { null }
    }
}

@Composable
fun HubApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("workhub_hub", Context.MODE_PRIVATE) }
    var active by remember { mutableStateOf<Int?>(null) }
    var visited by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var order by remember {
        mutableStateOf((prefs.getString("order", "0,1,2,3") ?: "0,1,2,3")
            .split(",").mapNotNull { it.toIntOrNull() }.filter { it in 0..3 }
            .let { if (it.size == 4) it else listOf(0, 1, 2, 3) })
    }
    var locked by remember { mutableStateOf(prefs.getBoolean("locked", false)) }
    // 检测提示开关（同步 iOS 1.7.26）：默认关闭，独立持久化，主页设置里改
    var vwmsDiag by remember { mutableStateOf(prefs.getBoolean("vwms.diag.enabled", false)) }
    var hongxunDiag by remember { mutableStateOf(prefs.getBoolean("hongxun.diag.enabled", false)) }
    // 主页点击打开效果（1.5.2，1.5.4 放慢）：软件界面由小变大、中心放大展开（scale zoom）+淡入，
    // 替代原卡片翻转；主页/快捷条玻璃效果保留。右滑返回不走此动画，
    // 快捷条切换走下面的 cube/arc slide 转场（1.5.7）。
    var openingId by remember { mutableStateOf<Int?>(null) }
    val openProgress = remember { Animatable(0f) } // 预置 0，回主页时复位
    var openJob by remember { mutableStateOf<Job?>(null) }
    // 右侧快捷条切换 cube/arc slide（1.5.7，第二种 ViewIsComming 类流畅转场仿实现，
    // 替代 1.5.5/1.5.6 Foldy 折叠——不再绕中央铰链折到侧面、不再中点换屏）：
    // 旧、新两屏全程同时可见、共用一条竖直接缝整屏滑动：新屏从右侧滑入、
    // 旧屏向左滑出，接缝 x = 屏宽×(1-p) 两屏严丝合缝（旧屏右边缘=新屏左边缘）；
    // 旧屏绕其右边缘（接缝）rotationY 0→-38°、新屏绕其左边缘（接缝）38°→0，
    // 像立方体相邻两面转过来（角度取 38° 而非 90°：90° 时中途两面各投影
    // 0.71 屏宽、两侧大面积裁切且文字严重变形，38° 中途各 19° 投影约
    // 0.95 屏宽，只有轻微透视收窄，滑动感为主、cube 感为辅，更流畅）；
    // 弧线感：两屏同步 scale 1→0.965→1（sin(πp) 弧线，中途略缩、两端回正）
    // + 同步上移 sin(πp)×2.5%屏宽再落回，轨迹走弧线而非直线；
    // 明暗：旧屏 alpha 1→0.72 渐暗（转离正面）、新屏 0.72→1 渐亮（转正），
    // 变暗并入本层 alpha 透出深色根背景，不叠遮罩层。全程约 0.56 秒，
    // FastOutSlowIn 缓动（起步快、落定柔，无中点停顿）。
    // 流畅做法沿用 1.5.6 逐项优化：去阴影去圆角裁切（逐帧重算最贵）、
    // 无额外遮罩层、转场前 WebFreeze 冻结网页（硬件层预合成纹理+停 JS
    // 定时器，动画只变换缓存纹理）并等一帧预热、转场中主页不组合且根
    // 背景直接深色、停靠模块 alpha=0 跳过绘制、非转场分支全属性复位
    // （graphicsLayer 未赋值属性保留旧值，不复位会残留角度/位移）。
    // 进度只在 graphicsLayer lambda 里读（绘制阶段），不逐帧重组；
    // 每帧只改 translation/rotationY/scale/alpha，transform-only。
    // 模块常驻不重建、登录态不变。switchFrom=滑出旧模块，active=滑入新模块。
    var switchFrom by remember { mutableStateOf<Int?>(null) }
    var switching by remember { mutableStateOf(false) }
    val switchProgress = remember { Animatable(0f) }
    var switchJob by remember { mutableStateOf<Job?>(null) }
    val switchGen = remember { intArrayOf(0) } // 防旧转场 finally 解冻新转场
    val scope = rememberCoroutineScope()
    var dragX by remember { mutableFloatStateOf(0f) }
    var scanRequest by remember { mutableStateOf<Int?>(null) } // 哪个模块请求扫码 0/3
    val widthPx = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.toPx() }

    fun cancelSwitch() {
        switchGen[0]++
        switchJob?.cancel(); switchJob = null; switching = false; switchFrom = null
        WebFreeze.unfreeze()
    }
    fun open(id: Int) {
        // 右侧快捷条切换 cube/arc slide：新软件从右侧滑入、旧软件向左
        // 滑出，两屏共用接缝同步滑动+绕接缝轻转+弧线缩放，约 0.56 秒。
        // 转场中忽略重复切换（快捷条此时也隐藏），防连点错位。
        val from = active
        if (switching || from == id) return
        openJob?.cancel(); openJob = null; openingId = null
        scope.launch { openProgress.snapTo(0f) }
        visited = visited + id // 目标模块先常驻组合，展开时不重建、登录态不变
        dragX = 0f
        if (from == null) { active = id; return }
        val gen = ++switchGen[0]
        switchJob = scope.launch {
            try {
                switchProgress.snapTo(0f)
                // 预合成：先冻结网页层（硬件层纹理+停 JS 重绘），再同步翻转
                // switching/active（p=0 时旧屏正对全屏、新屏整屏停在右侧
                // 屏外，接缝在右边缘，无闪屏），等一帧让两屏纹理都上传
                // GPU 后才开始动画，首帧不现合成纹理掉帧。
                WebFreeze.freeze()
                switchFrom = from; active = id; switching = true
                withFrameNanos { }
                switchProgress.animateTo(1f,
                    tween(durationMillis = 560, easing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)))
            } finally {
                if (switchGen[0] == gen) {
                    switching = false; switchFrom = null; switchJob = null
                    WebFreeze.unfreeze()
                }
            }
        }
    }
    fun openWithZoom(id: Int) {
        if (openingId != null || active != null) return
        cancelSwitch()
        openingId = id
        visited = visited + id; active = id; dragX = 0f
        openJob = scope.launch {
            openProgress.snapTo(0f)
            // 弹簧展开（1.5.4 放慢，解决太快看不出）：旧 stiffness 400 约 0.23 秒就定格；
            // 改 stiffness 55 + damping 0.88，约 0.65 秒平滑定格（微过冲），alpha 同步淡入
            openProgress.animateTo(1f,
                spring(dampingRatio = 0.88f, stiffness = 55f))
            openingId = null; openJob = null
        }
    }
    fun goHome() {
        cancelSwitch()
        openJob?.cancel(); openJob = null; openingId = null
        scope.launch { openProgress.snapTo(0f) }
        active = null; dragX = 0f
        try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 50)
            .startTone(ToneGenerator.TONE_PROP_BEEP, 80) } catch (e: Exception) { }
        try {
            val v = if (Build.VERSION.SDK_INT >= 31)
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            else @Suppress("DEPRECATION") context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) { }
    }

    BackHandler(enabled = active != null) { goHome() }

    // 转场中根背景直接深色衬托两屏明暗，不再叠一层全屏衬底（少一层 overdraw）
    Box(Modifier.fillMaxSize().background(if (switching) Color(0xFF0B0F1A) else Color(0xFFF4F6FB))) {
        // 主页（常驻底层）；转场中不组合：渐变+卡片阴影不参与转场帧绘制，
        // 处置成本落在动画开始前的预热帧，转场完恢复（主页无重要状态）
        if (!switching) HomeScreen(order, locked,
            vwmsDiag, hongxunDiag,
            onVwmsDiag = { vwmsDiag = it; prefs.edit().putBoolean("vwms.diag.enabled", it).apply() },
            onHongxunDiag = { hongxunDiag = it; prefs.edit().putBoolean("hongxun.diag.enabled", it).apply() },
            onOpen = { openWithZoom(it) },
            onMove = { id, dir ->
                val list = order.toMutableList(); val i = list.indexOf(id)
                val j = i + dir
                if (i >= 0 && j in list.indices) {
                    list[i] = list[j]; list[j] = id; order = list
                    prefs.edit().putString("order", list.joinToString(",")).apply()
                }
            },
            onToggleLock = { locked = !locked; prefs.edit().putBoolean("locked", locked).apply() })

        // 模块层：访问过的常驻不刷新，当前模块全屏，其余移出屏幕外（右侧停靠，
        // alpha=0 跳过绘制）。快捷切换 cube/arc slide 中：旧、新两屏全程
        // 同时滑动、共用竖直接缝（旧屏右边缘=新屏左边缘=x 屏宽×(1-p)），
        // 各自绕接缝 rotationY 轻转（旧 0→-38°、新 38°→0）+ 同步弧线
        // scale/上移 + 明暗交替；进度只在 graphicsLayer lambda 里读，
        // 只走绘制阶段不逐帧重组；每帧只改变换属性、无阴影模糊无圆角
        // 裁切无遮罩层，transform-only。
        for (m in HUB_MODULES) {
            if (m.id !in visited) continue
            val isActive = active == m.id
            val isSwitchFrom = switching && switchFrom == m.id
            val isSwitchIn = switching && isActive
            Box(Modifier.fillMaxSize()
                .zIndex(when { isActive -> 3f; isSwitchFrom -> 2f; else -> 1f })
                .offset {
                    val x = when {
                        isSwitchFrom || isSwitchIn -> 0f
                        isActive -> dragX
                        else -> widthPx
                    }
                    IntOffset(x.roundToInt(), 0)
                }
                .graphicsLayer {
                    when {
                        isSwitchFrom || isSwitchIn -> {
                            val p = switchProgress.value.coerceIn(0f, 1f)
                            val arc = sin(p * Math.PI.toFloat()) // 0→1→0 弧线权重
                            // 接缝为共同转轴：旧屏绕右边缘、新屏绕左边缘；
                            // translationX 使接缝两屏同 x（屏宽×(1-p)），
                            // 滑动中严丝合缝、无缝隙无重叠
                            transformOrigin = if (isSwitchFrom) TransformOrigin(1f, 0.5f)
                                              else TransformOrigin(0f, 0.5f)
                            cameraDistance = widthPx * 2.8f // 轻透视：远边略缩
                            rotationY = if (isSwitchFrom) -38f * p else 38f * (1f - p)
                            translationX = if (isSwitchFrom) -widthPx * p
                                           else widthPx * (1f - p)
                            // 弧线轨迹：两屏同步上移再落回 + 中途略缩，
                            // 同 Y 同 scale 保证接缝不错位
                            translationY = -widthPx * 0.025f * arc
                            val sc = 1f - 0.035f * arc
                            scaleX = sc; scaleY = sc
                            // 明暗交替并入本层 alpha（透出深色根背景即变暗），
                            // 不叠全屏黑色遮罩层；两端屏外屏 alpha 不可见、
                            // 定格前已回正，无跳变
                            alpha = if (isSwitchFrom) 1f - 0.28f * p
                                    else 0.72f + 0.28f * p
                            // 去阴影模糊、去圆角裁切：这两样在 rotationY
                            // 逐帧变化时逐帧重算，是 1.5.5 卡顿主因
                            shadowElevation = 0f
                            clip = false
                        }
                        isActive && openingId == m.id -> {
                            // 中心放大展开：0.70 -> 1.0（弹簧可轻微过冲后定格），同步淡入；
                            // 展开中带圆角裁切，定格后圆角归零全屏
                            val p = openProgress.value
                            transformOrigin = TransformOrigin.Center
                            rotationY = 0f; translationX = 0f; translationY = 0f; shadowElevation = 0f
                            scaleX = 0.70f + 0.30f * p
                            scaleY = scaleX
                            alpha = p.coerceIn(0f, 1f)
                            shape = RoundedCornerShape((28f * (1f - p.coerceIn(0f, 1f))).dp)
                            clip = true
                        }
                        else -> {
                            // 全属性复位（graphicsLayer 未赋值属性保留旧值，
                            // 滑出旧屏的 -38°/位移不复位会残留到下次打开）；
                            // 停靠模块 alpha=0 跳过绘制，不参与每帧合成
                            rotationY = 0f; translationX = 0f; translationY = 0f
                            scaleX = 1f; scaleY = 1f
                            shadowElevation = 0f; clip = false
                            alpha = if (isActive) 1f else 0f
                        }
                    }
                }
                .background(Color.White)) {
                when (m.id) {
                    0 -> VwmsModule(active = isActive, diagEnabled = vwmsDiag, scanSignal = scanRequest == 0,
                        onScanHandled = { if (scanRequest == 0) scanRequest = null })
                    1 -> ScannerApp(active = isActive)
                    2 -> YuDiaoModule()
                    3 -> HongXunModule(active = isActive, diagEnabled = hongxunDiag, scanSignal = scanRequest == 3,
                        onScanHandled = { if (scanRequest == 3) scanRequest = null })
                }
            }
        }

        // 左边缘右滑回主页（跟手）；转场中禁用边缘拖动与快捷条，防中途打断错位
        if (active != null && !switching) {
            Box(Modifier.width(24.dp).fillMaxHeight().zIndex(4f)
                .pointerInput(active) {
                    detectHorizontalDragGestures(
                        onDragEnd = { if (dragX > widthPx / 3) goHome() else dragX = 0f },
                        onDragCancel = { dragX = 0f }
                    ) { _, amount -> dragX = (dragX + amount).coerceIn(0f, widthPx) }
                })
            // 放大展开动画期间先不显示快捷条，定格后再出现
            if (openingId == null) SideSwitcher(active = active!!,
                onScan = { scanRequest = active },
                onSwitch = { open(it) })
        }
    }
}

@Composable
private fun HomeScreen(order: List<Int>, locked: Boolean,
                       vwmsDiag: Boolean, hongxunDiag: Boolean,
                       onVwmsDiag: (Boolean) -> Unit, onHongxunDiag: (Boolean) -> Unit,
                       onOpen: (Int) -> Unit,
                       onMove: (Int, Int) -> Unit, onToggleLock: () -> Unit) {
    var showSettings by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()
        .background(Brush.linearGradient(listOf(Color(0xFFEBF5FF), Color(0xFFF5F0FF), Color.White)))
        .padding(20.dp)) {
        Spacer(Modifier.height(36.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("仓储工作台", fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text("选择要进入的软件", color = Color.Gray, fontSize = 14.sp)
            }
            // 设置入口（玻璃胶囊）：排序锁定+检测开关都在设置里（iOS 1.7.26/1.7.27）
            Surface(shape = RoundedCornerShape(50), color = Color.White.copy(alpha = 0.55f),
                modifier = Modifier.border(1.dp,
                    Brush.linearGradient(listOf(Color.White.copy(alpha = 0.9f), Color.White.copy(alpha = 0.25f))),
                    RoundedCornerShape(50)),
                onClick = { showSettings = true }) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Settings, contentDescription = "设置",
                        tint = Color.Gray, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("设置", fontSize = 13.sp, color = Color.Gray)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        for (id in order) {
            val m = HUB_MODULES[id]
            Card(Modifier.fillMaxWidth().padding(vertical = 7.dp)
                .shadow(14.dp, RoundedCornerShape(20.dp),
                    ambientColor = m.color.copy(alpha = 0.16f), spotColor = m.color.copy(alpha = 0.16f))
                .border(1.2.dp,
                    Brush.linearGradient(listOf(Color.White.copy(alpha = 0.95f),
                        m.color.copy(alpha = 0.35f), Color.White.copy(alpha = 0.25f))),
                    RoundedCornerShape(20.dp))
                .clickable { onOpen(id) },
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.55f))) {
                Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(54.dp).clip(RoundedCornerShape(15.dp))
                        .background(Brush.linearGradient(listOf(m.color, m.color.copy(alpha = 0.65f)))),
                        contentAlignment = Alignment.Center) {
                        Icon(m.icon, contentDescription = m.title, tint = Color.White,
                            modifier = Modifier.size(30.dp))
                    }
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(m.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        Text(m.subtitle, color = Color.Gray, fontSize = 14.sp)
                    }
                    if (!locked) {
                        IconButton(onClick = { onMove(id, -1) }) {
                            Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "上移") }
                        IconButton(onClick = { onMove(id, 1) }) {
                            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "下移") }
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Text("仓储工作台安卓 1.5.7 正式版", color = Color.Gray, fontSize = 12.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally))
        Spacer(Modifier.height(12.dp))
    }
    if (showSettings) {
        AlertDialog(onDismissRequest = { showSettings = false },
            title = { Text("设置") },
            text = {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("主页排序锁定")
                            Text("锁定后隐藏上移/下移按钮防误触", fontSize = 12.sp, color = Color.Gray)
                        }
                        Switch(checked = locked, onCheckedChange = { onToggleLock() })
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("上汽检测提示")
                            Text("默认关闭，打开后底部显示检测小条", fontSize = 12.sp, color = Color.Gray)
                        }
                        Switch(checked = vwmsDiag, onCheckedChange = onVwmsDiag)
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("鸿讯检测提示")
                            Text("默认关闭，打开后底部显示检测小条", fontSize = 12.sp, color = Color.Gray)
                        }
                        Switch(checked = hongxunDiag, onCheckedChange = onHongxunDiag)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSettings = false }) { Text("完成") } })
    }
}

/** 快捷条一次拖动的会话数据（普通对象、非 Compose State）：
 *  拖动每帧只改这里 + Animatable，不写 State、不写 SharedPreferences，
 *  不触发重组，拖动才跟手。 */
private class SideDragSession {
    var initialized = false
    var startFingerY = 0f
    var startOffsetY = 0f
    // 拖动超阈值后置位，松手触发的点击被吞掉并消费此标记；
    // 若拖动始于条身空白处没有点击跟随，标记在松手 800ms 后自动失效，不吞下一次轻点
    var suppressClick = false
    var suppressUntilMs = 0L
    var settleJob: Job? = null
    var snapJob: Job? = null
}

/** 右侧玻璃快捷条：蓝色小把手展开，扫码+另外三个软件，3 秒自动收起，可上下拖动。
 *  拖动按成熟方案重写（1.5.3，旧版不顺滑根因：拖动中无界可拖出屏、松手硬 clamp
 *  到固定 ±600px 瞬移回弹、无惯性无弹簧、未 consume 变化、每帧写 State）：
 *  Animatable<Float> 存 Y 偏移，Modifier.offset lambda 读取只走布局阶段不重组；
 *  detectDragGestures onDrag 中 snapTo 1:1 跟随手指并 consume；越界橡皮筋阻尼；
 *  松手 VelocityTracker 取速度，animateDecay 惯性滑行，越界则 spring 吸附回
 *  合法范围（按屏幕高/条高算，条身完整留在屏内）；新拖动 snapTo 打断进行中动画。
 *  防误打开：拖动距离超阈值（12dp）标记取消本次点击，松手不启动扫码/不切换/
 *  把手不展开；正常轻点（未超阈值）照常。 */
@Composable
private fun SideSwitcher(active: Int, onScan: () -> Unit, onSwitch: (Int) -> Unit) {
    var expanded by remember(active) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val offsetAnim = remember { Animatable(0f) }
    val session = remember { SideDragSession() }
    val velocityTracker = remember { VelocityTracker() }
    val density = LocalDensity.current
    val screenHeightPx = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    val itemCount = (if (active == 0 || active == 3) 1 else 0) + 3
    // 展开条高估算：上下 padding 14dp×2 + 每项约 62dp（46 图标+文字）+ 项间 14dp
    val expandedHeightPx = with(density) { (28 + itemCount * 62 + (itemCount - 1) * 14).dp.toPx() }
    val handleHeightPx = with(density) { 68.dp.toPx() }
    val marginPx = with(density) { 12.dp.toPx() }
    val maxOvershootPx = with(density) { 72.dp.toPx() }
    val dragCancelThresholdPx = with(density) { 12.dp.toPx() }
    // 合法范围：居中基准上下各能移多少，条身完整留在屏内（留 12dp 边距）
    fun boundFor(isExpanded: Boolean): Float =
        ((screenHeightPx - if (isExpanded) expandedHeightPx else handleHeightPx) / 2f - marginPx)
            .coerceAtLeast(0f)
    // pointerInput(Unit) 只建一次手势检测，界限经 State 读取，展开/收起后自动用新界限
    val maxOffsetState = rememberUpdatedState(boundFor(expanded))
    val decaySpec = remember { exponentialDecay<Float>() }
    var expandTick by remember { mutableIntStateOf(0) } // 拖动时重置 3 秒自动收起计时

    /** 越界橡皮筋：界内 1:1，界外只跟随 35% 且封顶，松手弹簧拉回，不硬停不瞬移。 */
    fun rubberBand(raw: Float, bound: Float): Float {
        if (raw in -bound..bound) return raw
        val sign = if (raw > 0f) 1f else -1f
        val excess = abs(raw) - bound
        return sign * (bound + (excess * 0.35f).coerceAtMost(maxOvershootPx))
    }

    /** 松手落定：惯性目标在界内走 animateDecay 自然减速；
     *  已越界或惯性将越界则 spring 带初速度吸附回界内，不硬 clamp 跳变。 */
    fun settle(velocityY: Float) {
        val bound = maxOffsetState.value
        val current = offsetAnim.value
        session.settleJob?.cancel()
        session.settleJob = scope.launch {
            val decayTarget = decaySpec.calculateTargetValue(current, velocityY)
            if (current in -bound..bound && decayTarget in -bound..bound) {
                if (abs(velocityY) > 1f) offsetAnim.animateDecay(velocityY, decaySpec)
            } else {
                offsetAnim.animateTo(decayTarget.coerceIn(-bound, bound),
                    spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
                    initialVelocity = velocityY)
            }
        }
    }

    fun onBarDragStart() {
        session.suppressClick = false
        session.initialized = false
        velocityTracker.resetTracking()
        // 新拖动打断进行中的惯性/吸附动画，snapTo 停在当前位再跟手
        session.settleJob?.cancel(); session.settleJob = null
        val current = offsetAnim.value
        session.snapJob?.cancel()
        session.snapJob = scope.launch { offsetAnim.snapTo(current) }
        expandTick++
    }

    fun onBarDrag(change: PointerInputChange) {
        change.consume()
        // 手指绝对 Y = 局部 Y + 当前偏移：条身跟随移动时局部坐标基本不变，
        // 直接累加局部增量会与自身位移互相抵消造成滞后/抖动，必须换算到父坐标。
        val fingerY = change.position.y + offsetAnim.value
        if (!session.initialized) {
            session.initialized = true
            session.startFingerY = fingerY
            session.startOffsetY = offsetAnim.value
        }
        velocityTracker.addPosition(change.uptimeMillis, Offset(0f, fingerY))
        val totalDrag = fingerY - session.startFingerY
        if (!session.suppressClick && abs(totalDrag) > dragCancelThresholdPx) {
            session.suppressClick = true
            // 拖动中（包括拖住不动）一直有效，直到松手后的点击被消费；只写一次
            session.suppressUntilMs = System.currentTimeMillis() + 60_000L
        }
        // 绝对目标值而非增量累加：取消未执行的上一帧 snap 不丢位移，最新帧为准 1:1 跟手
        val target = rubberBand(session.startOffsetY + totalDrag, maxOffsetState.value)
        session.snapJob?.cancel()
        session.snapJob = scope.launch { offsetAnim.snapTo(target) }
    }

    fun onBarDragEnd() {
        expandTick++
        // 点击若还没触发，只给它 800ms 窗口被吞；已被消费则不再续期
        if (session.suppressClick) session.suppressUntilMs = System.currentTimeMillis() + 800L
        val velocityY = try { velocityTracker.calculateVelocity().y } catch (e: Exception) { 0f }
        settle(velocityY)
    }

    fun onBarDragCancel() {
        if (session.suppressClick) session.suppressUntilMs = System.currentTimeMillis() + 800L
        settle(0f)
    }

    /** 轻点才执行；拖动超阈值后的松手点击直接吞掉。 */
    fun guardedClick(action: () -> Unit) {
        if (session.suppressClick && System.currentTimeMillis() < session.suppressUntilMs) {
            session.suppressClick = false
            return
        }
        session.suppressClick = false
        action()
    }

    LaunchedEffect(expanded, expandTick) { if (expanded) { delay(3000); expanded = false } }
    // 把手拖到极端位置再展开，展开条比把手高可能出屏：spring 吸附回展开合法范围
    LaunchedEffect(expanded) {
        if (expanded) {
            val bound = boundFor(true)
            if (offsetAnim.value !in -bound..bound) {
                session.settleJob?.cancel()
                session.settleJob = scope.launch {
                    offsetAnim.animateTo(offsetAnim.value.coerceIn(-bound, bound),
                        spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow))
                }
            }
        }
    }

    val barDragModifier = Modifier.pointerInput(Unit) {
        detectDragGestures(
            onDragStart = { onBarDragStart() },
            onDragEnd = { onBarDragEnd() },
            onDragCancel = { onBarDragCancel() }
        ) { change, _ -> onBarDrag(change) }
    }

    Box(Modifier.fillMaxSize().zIndex(5f), contentAlignment = Alignment.CenterEnd) {
        AnimatedVisibility(expanded,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut()) {
            Column(
                Modifier.offset { IntOffset(0, offsetAnim.value.roundToInt()) }
                    .width(76.dp)
                    .clip(RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp))
                    .background(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.72f), Color.White.copy(alpha = 0.45f))))
                    .border(1.dp, Brush.linearGradient(listOf(Color.White.copy(alpha = 0.9f), Color.White.copy(alpha = 0.3f))),
                        RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp))
                    .then(barDragModifier)
                    .padding(vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (active == 0 || active == 3) {
                    SwitcherItem(Icons.Filled.QrCodeScanner, "扫码", Color(0xFF2563EB)) {
                        guardedClick { expanded = false; onScan() }
                    }
                }
                for (m in HUB_MODULES.filter { it.id != active }) {
                    SwitcherItem(m.icon, m.title, m.color) {
                        guardedClick { expanded = false; onSwitch(m.id) }
                    }
                }
            }
        }
        if (!expanded) {
            Box(Modifier.offset { IntOffset(0, offsetAnim.value.roundToInt()) }
                .width(20.dp).height(68.dp)
                .clip(RoundedCornerShape(topStart = 10.dp, bottomStart = 10.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF2563EB), Color(0xFF1D4ED8))))
                .then(barDragModifier)
                .clickable { guardedClick { expanded = true } },
                contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.ChevronLeft, contentDescription = "快捷切换",
                    tint = Color.White, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun SwitcherItem(icon: ImageVector, title: String, color: Color, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable { onClick() }) {
        Box(Modifier.size(46.dp).clip(RoundedCornerShape(13.dp))
            .background(Brush.linearGradient(listOf(color, color.copy(alpha = 0.65f)))),
            contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = title, tint = Color.White, modifier = Modifier.size(24.dp))
        }
        Text(title, fontSize = 10.sp, maxLines = 1)
    }
}
