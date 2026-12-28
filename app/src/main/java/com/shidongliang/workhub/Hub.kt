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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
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
    var dragX by remember { mutableFloatStateOf(0f) }
    var scanRequest by remember { mutableStateOf<Int?>(null) } // 哪个模块请求扫码 0/3
    val widthPx = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.toPx() }

    fun open(id: Int) { visited = visited + id; active = id; dragX = 0f }
    fun goHome() {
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

    Box(Modifier.fillMaxSize().background(Color(0xFFF4F6FB))) {
        // 主页（常驻底层）
        HomeScreen(order, locked,
            onOpen = { open(it) },
            onMove = { id, dir ->
                val list = order.toMutableList(); val i = list.indexOf(id)
                val j = i + dir
                if (i >= 0 && j in list.indices) {
                    list[i] = list[j]; list[j] = id; order = list
                    prefs.edit().putString("order", list.joinToString(",")).apply()
                }
            },
            onToggleLock = { locked = !locked; prefs.edit().putBoolean("locked", locked).apply() })

        // 模块层：访问过的常驻不刷新，当前模块全屏，其余移出屏幕外
        for (m in HUB_MODULES) {
            if (m.id !in visited) continue
            val isActive = active == m.id
            Box(Modifier.fillMaxSize()
                .zIndex(if (isActive) 2f else 1f)
                .offset { IntOffset(if (isActive) dragX.roundToInt() else widthPx.roundToInt(), 0) }
                .background(Color.White)) {
                when (m.id) {
                    0 -> VwmsModule(active = isActive, scanSignal = scanRequest == 0,
                        onScanHandled = { if (scanRequest == 0) scanRequest = null })
                    1 -> ScannerApp(active = isActive)
                    2 -> YuDiaoModule()
                    3 -> HongXunModule(active = isActive, scanSignal = scanRequest == 3,
                        onScanHandled = { if (scanRequest == 3) scanRequest = null })
                }
            }
        }

        // 左边缘右滑回主页（跟手）
        if (active != null) {
            Box(Modifier.width(24.dp).fillMaxHeight().zIndex(4f)
                .pointerInput(active) {
                    detectHorizontalDragGestures(
                        onDragEnd = { if (dragX > widthPx / 3) goHome() else dragX = 0f },
                        onDragCancel = { dragX = 0f }
                    ) { _, amount -> dragX = (dragX + amount).coerceIn(0f, widthPx) }
                })
            SideSwitcher(active = active!!,
                onScan = { scanRequest = active },
                onSwitch = { open(it) })
        }
    }
}

@Composable
private fun HomeScreen(order: List<Int>, locked: Boolean, onOpen: (Int) -> Unit,
                       onMove: (Int, Int) -> Unit, onToggleLock: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Spacer(Modifier.height(36.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("仓储工作台", fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text("选择要进入的软件", color = Color.Gray, fontSize = 14.sp)
            }
            IconButton(onClick = onToggleLock) {
                Icon(if (locked) Icons.Filled.Lock else Icons.Filled.LockOpen,
                    contentDescription = if (locked) "解锁排序" else "锁定排序")
            }
        }
        Spacer(Modifier.height(24.dp))
        for (id in order) {
            val m = HUB_MODULES[id]
            Card(Modifier.fillMaxWidth().padding(vertical = 7.dp)
                .clickable { onOpen(id) },
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White)) {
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
        Text("仓储工作台安卓 1.3.0 正式版", color = Color.Gray, fontSize = 12.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally))
        Spacer(Modifier.height(12.dp))
    }
}

/** 右侧玻璃快捷条：蓝色小把手展开，扫码+另外三个软件，3 秒自动收起，可上下拖动。 */
@Composable
private fun SideSwitcher(active: Int, onScan: () -> Unit, onSwitch: (Int) -> Unit) {
    var expanded by remember(active) { mutableStateOf(false) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(expanded) { if (expanded) { delay(3000); expanded = false } }
    Box(Modifier.width(90.dp).fillMaxHeight().align(Alignment.CenterEnd).zIndex(5f), contentAlignment = Alignment.CenterEnd) {
        AnimatedVisibility(expanded,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut()) {
            Column(
                Modifier.offset { IntOffset(0, (offsetY + dragY).roundToInt()) }
                    .width(76.dp)
                    .clip(RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp))
                    .background(Color.White.copy(alpha = 0.92f))
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragEnd = { offsetY = (offsetY + dragY).coerceIn(-600f, 600f); dragY = 0f },
                            onDragCancel = { dragY = 0f }
                        ) { _, amount -> dragY += amount }
                    }
                    .padding(vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (active == 0 || active == 3) {
                    SwitcherItem(Icons.Filled.QrCodeScanner, "扫码", Color(0xFF2563EB)) {
                        expanded = false; onScan()
                    }
                }
                for (m in HUB_MODULES.filter { it.id != active }) {
                    SwitcherItem(m.icon, m.title, m.color) { expanded = false; onSwitch(m.id) }
                }
            }
        }
        if (!expanded) {
            Box(Modifier.offset { IntOffset(0, offsetY.roundToInt()) }
                .width(20.dp).height(68.dp)
                .clip(RoundedCornerShape(topStart = 10.dp, bottomStart = 10.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF2563EB), Color(0xFF1D4ED8))))
                .clickable { expanded = true },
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
