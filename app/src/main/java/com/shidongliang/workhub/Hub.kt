package com.shidongliang.workhub

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.abs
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

/** 系统内存警告信号（1.5.12）：MainActivity.onTrimMemory/onLowMemory 转发到这里，
 *  Hub 收到临界级别时释放停靠模块（见 HubApp 内处理）。普通对象+Compose 状态，
 *  任意线程可写、主线程组合读取。 */
object MemoryTrim {
    var level by mutableIntStateOf(0)
    var tick by mutableIntStateOf(0)
    fun onTrim(l: Int) { level = l; tick++ }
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
    // 窗口化模式（1.5.15 同步 iOS 1.7.43）：主页设置开关默认关；开后四模块
    // 小窗口拖标题栏移动/右下角缩放/点标题栏置前/最大化/关闭藏窗（常驻不拆、
    // 登录保留，主页在底下点卡片重开）；关恢复全屏+右滑返回。相机只聚焦窗口跑。
    var windowEnabled by remember { mutableStateOf(prefs.getBoolean("workhub.window.enabled", false)) }
    val winOrigin = remember { mutableStateMapOf<Int, Offset>() } // dp
    val winSize = remember { mutableStateMapOf<Int, Size>() } // dp
    val winZ = remember { mutableStateMapOf<Int, Int>() }
    var winZTop by remember { mutableIntStateOf(0) }
    var winClosed by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var winMaximized by remember { mutableStateOf<Set<Int>>(emptySet()) }
    fun focusWindow(id: Int) {
        visited = visited + id; winClosed = winClosed - id
        winZTop++; winZ[id] = winZTop; active = id
    }
    // 主页点击打开效果（1.5.2，1.5.4 放慢）：软件界面由小变大、中心放大展开（scale zoom）+淡入，
    // 替代原卡片翻转；主页/快捷条玻璃效果保留。右滑返回不走此动画，
    // 快捷条切换走下面的多任务卡片叠放转场（1.5.8，替代 1.5.7 立方体）。
    var openingId by remember { mutableStateOf<Int?>(null) }
    val openProgress = remember { Animatable(0f) } // 预置 0，回主页时复位
    var openJob by remember { mutableStateOf<Job?>(null) }
    // 右侧快捷条切换多任务卡片叠放滑动缩放（1.5.8，删除 1.5.7 立方体
    // cube 接缝转场：不再 rotationY 绕接缝转动、无透视变形）：
    // 像系统多任务界面，两屏变圆角卡片叠放滑动：旧卡从全屏缩小
    // scale 1→0.86、向左滑 -0.42 屏宽、渐暗 alpha 1→0.55，退到后层
    // （z=2）；新卡以 scale 0.86 从右侧屏外滑入（translationX
    // 0.95 屏宽→0）、同步放大到全屏 1.0，叠在旧卡上面（z=3，不透明）；
    // 中途两卡同为约 0.93 大小、左右错开叠放，上下露出深色背景和
    // 28dp 圆角，卡片叠放感明显；落定新卡全屏回正、旧卡被完全盖住
    // 后停靠，无跳变。全程 520ms，缓动 (0.3,0.05,0.2,1)：首帧动 0.9%、
    // 100ms 到 23%，按下即动，单帧最大位移约 8.1% 屏宽不猛冲，落定柔和
    // （旧 FastOutSlowIn 起步斜率 0，首帧只动 0.2% 像迟滞再猛冲）。
    // 预合成 transform-only（流畅核心，1.5.10 修正时序）：点击当帧先把
    // 新屏整屏放到旧屏正下方（旧屏不透明白底完全遮住，看不见）真绘制，
    // 纹理预先光栅化/上传 GPU，绘制完成之后才停网页 JS 定时器，然后
    // 开始动画——新屏此前停靠屏外 alpha=0 从未真绘制，不预合成就要在
    // 滑入首几帧现合成纹理掉帧。动画每帧只改已缓存纹理的
    // translation/scale/alpha 图层属性，不重绘网页、不逐帧重组（进度
    // 只在 graphicsLayer lambda 绘制阶段读）；无阴影模糊（逐帧重算最贵，
    // 深度靠缩放/错位/变暗/深色背景），圆角用同一固定形状对象复用、
    // 裁切随图层缓存，不逐帧新建；停靠模块 alpha=0 跳过绘制，非转场
    // 分支全属性复位（防缩放/位移/圆角残留到下次打开）。
    // 落定帧分摊：主页转场中 alpha=0 保组合（不处置，落定不在定格帧
    // 重建渐变+卡片阴影）；动画结束先定格、等一帧再解冻网页重绘。
    // 模块常驻不重建、登录态不变。switchFrom=退后旧模块，active=滑入新模块。
    val cardShape = remember { RoundedCornerShape(28.dp) } // 转场卡片固定圆角，复用同一对象
    var switchFrom by remember { mutableStateOf<Int?>(null) }
    var switching by remember { mutableStateOf(false) }
    var prewarmId by remember { mutableStateOf<Int?>(null) } // 预合成中的目标模块（旧屏正下方真绘制两帧）
    val switchProgress = remember { Animatable(0f) }
    var switchJob by remember { mutableStateOf<Job?>(null) }
    val switchGen = remember { intArrayOf(0) } // 防旧转场 finally 解冻新转场
    // 同步重入锁（1.5.10）：switching/prewarmId 要等协程跑起来才置位，
    // 连点两个快捷项时协程还没跑、状态守卫拦不住，会 launch 两个转场
    // 互相覆盖 switchJob/预热目标。普通布尔在点击当帧同步置位才拦得住。
    val switchInFlight = remember { booleanArrayOf(false) }
    val scope = rememberCoroutineScope()
    var dragX by remember { mutableFloatStateOf(0f) }
    var scanRequest by remember { mutableStateOf<Int?>(null) } // 哪个模块请求扫码 0/3
    // 内存警告清理（1.5.12，同步 iOS）：RUNNING_LOW(10) 只清全部 WebView
    // 内存缓存；真临界级别 RUNNING_CRITICAL(15)/MODERATE(60)/COMPLETE(80，
    // 含 onLowMemory)再释放停靠模块的常驻组合（WebView destroy、相机解绑、
    // 扫码记录重载），只留当前模块不动——当前页业务/登录态不受影响，停靠
    // 模块下次进入重新挂载，Cookie+本机加密凭据自动登录照旧。UI_HIDDEN(20)/
    // BACKGROUND(40) 是切后台的常规通知，不拆模块，免得每次切后台回来都要
    // 重载。与其被系统整进程杀掉全部丢失，不如先主动让出停靠模块的内存。
    // 动画中只清缓存不拆模块，防转场目标被中途销毁错位。
    LaunchedEffect(MemoryTrim.tick) {
        if (MemoryTrim.tick == 0) return@LaunchedEffect
        val level = MemoryTrim.level
        if (level == 10 || level == 15 || level == 60 || level == 80)
            WebFreeze.clearMemoryCaches()
        if ((level == 15 || level == 60 || level == 80) &&
            !switching && openingId == null && prewarmId == null && !windowEnabled) {
            val keep = active?.let { setOf(it) } ?: emptySet()
            if (visited != keep) visited = keep
        }
    }
    val widthPx = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
    val floatDyPx = with(LocalDensity.current) { 14.dp.toPx() } // 卡片上浮位移（graphicsLayer 内不能读 CompositionLocal）

    fun cancelSwitch() {
        switchGen[0]++; switchInFlight[0] = false
        switchJob?.cancel(); switchJob = null; switching = false; switchFrom = null; prewarmId = null
        WebFreeze.unfreeze() // 幂等：没冻结时是空操作，不再无谓触碰网页层
    }
    fun open(id: Int) {
        // 右侧快捷条切换多任务卡片叠放：旧卡缩小左滑退后、新卡从右
        // 滑入放大叠上，约 0.52 秒。
        // 转场/预合成中忽略重复切换，防连点错位；同步锁在点击当帧置位，
        // 不等协程（旧版协程跑起来前连点会 launch 两个转场互相覆盖）。
        if (windowEnabled) { focusWindow(id); return }
        val from = active
        if (switchInFlight[0] || switching || prewarmId != null || from == id) return
        // 只在真有打开动画在跑时才取消/复位：旧版每次切换都无条件
        // launch 一个 snapTo 协程+写一遍空状态，白白多一轮调度与重组。
        if (openingId != null) {
            openJob?.cancel(); openJob = null; openingId = null
            if (openProgress.value != 0f) scope.launch { openProgress.snapTo(0f) }
        }
        val firstVisit = id !in visited
        if (firstVisit) visited = visited + id // 目标模块先常驻组合，展开时不重建、登录态不变
        if (dragX != 0f) dragX = 0f
        if (from == null) { active = id; return }
        switchInFlight[0] = true
        val gen = ++switchGen[0]
        // 预合成目标在点击当帧同步置位（1.5.10）：点击这一帧本身就是
        // 预热帧，新屏整屏放到旧屏正下方真绘制（旧屏不透明白底完全
        // 遮住、无闪屏），纹理先光栅化/上传 GPU。旧版等协程排队跑起来
        // 才置位，点击后先空等一帧才开始预热，像卡一下才动。
        prewarmId = id
        switchJob = scope.launch {
            try {
                // 正常路径进度已在上次落定时复位为 0，不再 snap（snap 会
                // 多占一帧调度）；只有被取消打断过才需要补复位。
                if (switchProgress.value != 0f) switchProgress.snapTo(0f)
                withFrameNanos { }
                withFrameNanos { }
                // 拆挂载与动画（1.5.12）：首次进入的目标模块在预热帧里才刚
                // 挂载（WebView 构造+loadUrl / 相机绑定都是重活），再多等
                // 两帧让挂载/布局/首绘落定，之后才冻结+开始卡片动画，
                // 不让挂载峰值与全屏合成动画同帧叠加（点软件闪退/内存
                // 峰值来源之一）。已常驻模块不额外等待，切换速度不变。
                if (firstVisit) { withFrameNanos { }; withFrameNanos { } }
                if (switchGen[0] != gen) return@launch // 已被取消/回主页接管，finally 不解冻（接管方已处理）
                // 预热绘制完成之后才冻结网页（1.5.10 时序修正）：旧版先
                // freeze（onPause+停定时器+切硬件层）再预热，被暂停的
                // 网页根本不产生新栅格，预热白等两帧，动画首帧仍要现
                // 合成纹理掉帧；切硬件层还会让全部网页层失效重栅格，
                // 正落在点击帧。现 freeze 只停 JS 定时器（见 WebFreeze），
                // 不触碰图层类型，预热纹理直接被动画变换。
                WebFreeze.freeze()
                prewarmId = null
                switchFrom = from; active = id; switching = true
                // 卡片上浮（1.5.15 同步 iOS 1.7.43）：弹簧约 0.55 秒
                switchProgress.animateTo(1f, spring(dampingRatio = 0.88f, stiffness = 90f))
                // 落定分摊：先定格（新屏回正、旧屏停靠），等一帧后 finally
                // 才解冻网页，避免定格与网页恢复挤在同一帧顿一下；进度在
                // 定格后顺手复位 0（此时无读者，不触发重绘），下次切换
                // 点击当帧就能预热，不用再 snap。
                if (switchGen[0] == gen) {
                    switching = false; switchFrom = null
                    withFrameNanos { }
                    if (switchProgress.value != 0f) switchProgress.snapTo(0f)
                }
            } finally {
                if (switchGen[0] == gen) {
                    switching = false; switchFrom = null; prewarmId = null; switchJob = null
                    switchInFlight[0] = false
                    WebFreeze.unfreeze()
                }
            }
        }
    }
    fun openWithZoom(id: Int) {
        if (windowEnabled) { focusWindow(id); return }
        if (openingId != null || active != null) return
        cancelSwitch()
        openingId = id // 先占位防重复点按，起始帧就绪后再切入（同步 iOS 先置小而透明再展开）
        openJob = scope.launch {
            // 先把进度复位到 0 再挂模块，避免首帧带着上次的进度 1 全屏闪现后
            // 又缩回去（残影来源之一）；模块首帧即 scale 0.70/alpha 0 真实渲染
            openProgress.snapTo(0f)
            visited = visited + id; active = id; dragX = 0f
            // 拆挂载与动画（1.5.12）：模块先挂载（进度 0=alpha 0，主页仍
            // 全显不淡出），等三帧让 WebView 构造/loadUrl、相机绑定、
            // 布局首绘落定，再开始展开动画。旧版挂载与全屏 scale 合成
            // 同帧启动，内存/CPU 峰值叠加，低内存机点软件易闪退。
            withFrameNanos { }; withFrameNanos { }; withFrameNanos { }
            if (openingId != id) return@launch // 已被回主页/取消接管
            // 弹簧展开（1.5.4 放慢，解决太快看不出）：旧 stiffness 400 约 0.23 秒就定格；
            // 改 stiffness 55 + damping 0.88，约 0.65 秒平滑定格（微过冲），alpha 同步淡入
            openProgress.animateTo(1f,
                spring(dampingRatio = 0.88f, stiffness = 90f)) // 卡片上浮约 0.55 秒
            openingId = null; openJob = null
        }
    }
    fun goHome() {
        cancelSwitch()
        openJob?.cancel(); openJob = null; openingId = null
        if (openProgress.value != 0f) scope.launch { openProgress.snapTo(0f) }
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

    // 稳定回调（1.5.10 防重复重组）：旧版每次 Hub 状态变化（预热开始/
    // 转场开始/落定等一串状态写）都新建 lambda 传给主页/模块/快捷条，
    // lambda 引用不等使它们全部不可跳过，主页渐变+四卡阴影、三个网页
    // 模块在转场起止帧被反复重组。remember 住同一引用后，参数没变的
    // 子树直接跳过重组；闭包读的是状态委托本身，拿到的始终是当前值。
    val onOpenStable = remember { { id: Int -> openWithZoom(id) } }
    val onMoveStable = remember { { id: Int, dir: Int ->
        val list = order.toMutableList(); val i = list.indexOf(id)
        val j = i + dir
        if (i >= 0 && j in list.indices) {
            list[i] = list[j]; list[j] = id; order = list
            prefs.edit().putString("order", list.joinToString(",")).apply()
        }
    } }
    val onToggleLockStable = remember { { locked = !locked; prefs.edit().putBoolean("locked", locked).apply() } }
    val onVwmsDiagStable = remember { { v: Boolean -> vwmsDiag = v; prefs.edit().putBoolean("vwms.diag.enabled", v).apply() } }
    val onHongxunDiagStable = remember { { v: Boolean -> hongxunDiag = v; prefs.edit().putBoolean("hongxun.diag.enabled", v).apply() } }
    val onVwmsScanHandled = remember { { if (scanRequest == 0) scanRequest = null } }
    val onHongxunScanHandled = remember { { if (scanRequest == 3) scanRequest = null } }
    val onSideScan = remember { { scanRequest = active } }
    val onSideSwitch = remember { { id: Int -> open(id) } }
    val onWindowToggleStable = remember { { v: Boolean ->
        windowEnabled = v; prefs.edit().putBoolean("workhub.window.enabled", v).apply()
        if (v) { active?.let { focusWindow(it) } } else { winClosed = emptySet(); winMaximized = emptySet() }
        Unit
    } }

    BackHandler(enabled = active != null) {
        if (windowEnabled) {
            val cur = active!!
            winClosed = winClosed + cur
            active = winZ.entries.filter { it.key !in winClosed && it.key in visited }
                .maxByOrNull { it.value }?.key
        } else goHome()
    }

    // 转场中根背景直接深色衬托两屏明暗，不再叠一层全屏衬底（少一层 overdraw）
    Box(Modifier.fillMaxSize().background(Color(0xFFF4F6FB))) {
        // 主页（常驻底层）；被软件全屏盖住时 alpha=0 保组合、跳过绘制
        // （1.5.10 显隐修正）：旧版只在转场中 alpha=0，平时在不透明
        // 软件层底下仍每帧绘制渐变+四卡阴影（整屏 overdraw），且落定帧
        // alpha 0→1 主页整屏重绘正落在定格帧。现预热/转场/软件全屏时
        // 都 alpha=0；只有真能看见时才画：主页本身、打开展开淡出
        // （1.5.9）、左边缘右滑拖动露出主页时（dragX 在绘制阶段读，
        // 拖动不触发重组）。
        Box(Modifier.fillMaxSize().graphicsLayer {
            alpha = when {
                windowEnabled -> 1f
                switching || prewarmId != null -> 0f
                openingId != null && active != null ->
                    1f - openProgress.value.coerceIn(0f, 1f)
                active != null && dragX == 0f -> 0f
                else -> 1f
            }
        }) {
        HomeScreen(order, locked,
            vwmsDiag, hongxunDiag, windowEnabled,
            onWindowToggle = onWindowToggleStable,
            onVwmsDiag = onVwmsDiagStable,
            onHongxunDiag = onHongxunDiagStable,
            onOpen = onOpenStable,
            onMove = onMoveStable,
            onToggleLock = onToggleLockStable)
        }

        // 模块层：访问过的常驻不刷新，当前模块全屏，其余移出屏幕外（右侧停靠，
        // alpha=0 跳过绘制）。快捷切换多任务卡片叠放中：旧卡缩小左滑退后
        // 变暗、新卡从右滑入放大叠上，两卡 28dp 圆角、深色背景衬托；
        // 进度只在 graphicsLayer lambda 里读，只走绘制阶段不逐帧重组；
        // 每帧只改 translation/scale/alpha 图层属性、无阴影模糊，
        // transform-only（纹理已预合成，见 open()）。
        for (m in HUB_MODULES) {
            if (m.id !in visited) continue
            val isActive = active == m.id
            val isSwitchFrom = switching && switchFrom == m.id
            val isSwitchIn = switching && isActive
            // 预合成：目标屏整屏放到当前屏正下方（z=2 < 当前屏 3，被其
            // 不透明白底完全遮住）真绘制两帧，纹理先上传 GPU 再开始动画
            val isPrewarm = prewarmId == m.id && !isActive
            // 减常驻全屏层（1.5.12）：停靠模块（非当前/非转场/非预热）已
            // 整体移到屏外，不再套全屏 graphicsLayer（alpha=0 也要建一整
            // 屏离屏层参与合成）也不垫全屏白底，只保留偏移定位；组合与
            // WebView/页面状态常驻不变。当前/转场/预热模块照旧走图层动画。
            if (windowEnabled) {
                if (m.id !in winClosed) {
                    val density = LocalDensity.current
                    val scrW = LocalConfiguration.current.screenWidthDp.toFloat()
                    val scrH = LocalConfiguration.current.screenHeightDp.toFloat()
                    val maximized = m.id in winMaximized
                    val origin = if (maximized) Offset(0f, 0f)
                        else winOrigin[m.id] ?: Offset(16f + m.id * 18f, 90f + m.id * 36f)
                    val size = if (maximized) Size(scrW, scrH)
                        else winSize[m.id] ?: Size((scrW - 32f).coerceAtLeast(240f),
                            (scrH - 220f).coerceIn(320f, 620f))
                    Box(Modifier.offset { IntOffset(
                            with(density) { origin.x.dp.roundToPx() },
                            with(density) { origin.y.dp.roundToPx() }) }
                        .size(size.width.dp, size.height.dp)
                        .zIndex(3f + (winZ[m.id] ?: 0))
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White)
                        .border(1.dp, if (isActive) m.color else Color.LightGray,
                            RoundedCornerShape(16.dp))) {
                        Column(Modifier.fillMaxSize()) {
                            Row(Modifier.fillMaxWidth().height(40.dp)
                                .background(m.color.copy(alpha = if (isActive) 0.18f else 0.08f))
                                .pointerInput(m.id, maximized) {
                                    detectDragGestures { change, drag ->
                                        change.consume(); focusWindow(m.id)
                                        if (!maximized) {
                                            val cur = winOrigin[m.id] ?: origin
                                            winOrigin[m.id] = Offset(
                                                (cur.x + drag.x / density.density)
                                                    .coerceIn(0f, (scrW - 120f).coerceAtLeast(0f)),
                                                (cur.y + drag.y / density.density)
                                                    .coerceIn(0f, (scrH - 80f).coerceAtLeast(0f)))
                                        }
                                    }
                                }
                                .clickable { focusWindow(m.id) }
                                .padding(start = 12.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(m.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f))
                                IconButton(onClick = {
                                    focusWindow(m.id)
                                    winMaximized = if (maximized) winMaximized - m.id
                                        else winMaximized + m.id
                                }, modifier = Modifier.size(36.dp)) {
                                    Icon(if (maximized) Icons.Filled.FullscreenExit
                                        else Icons.Filled.Fullscreen,
                                        contentDescription = "最大化", modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = {
                                    winClosed = winClosed + m.id
                                    if (active == m.id) active = winZ.entries
                                        .filter { it.key !in winClosed && it.key in visited }
                                        .maxByOrNull { it.value }?.key
                                }, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.Filled.Close, contentDescription = "关闭窗口",
                                        modifier = Modifier.size(18.dp))
                                }
                            }
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                when (m.id) {
                                    0 -> VwmsModule(active = isActive, diagEnabled = vwmsDiag,
                                        scanSignal = scanRequest == 0, onScanHandled = onVwmsScanHandled)
                                    1 -> ScannerApp(active = isActive, mountCamera = isActive)
                                    2 -> YuDiaoModule()
                                    3 -> HongXunModule(active = isActive, diagEnabled = hongxunDiag,
                                        scanSignal = scanRequest == 3, onScanHandled = onHongxunScanHandled)
                                }
                            }
                        }
                        if (!maximized) Box(Modifier.align(Alignment.BottomEnd).size(32.dp)
                            .pointerInput(m.id) {
                                detectDragGestures { change, drag ->
                                    change.consume(); focusWindow(m.id)
                                    val cur = winSize[m.id] ?: size
                                    winSize[m.id] = Size(
                                        (cur.width + drag.x / density.density)
                                            .coerceIn(240f, scrW),
                                        (cur.height + drag.y / density.density)
                                            .coerceIn(320f, scrH))
                                }
                            }, contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.OpenInFull, contentDescription = "缩放窗口",
                                tint = Color.Gray, modifier = Modifier.size(16.dp))
                        }
                    }
                }
                continue
            }
            val parked = !isActive && !isSwitchFrom && !isPrewarm
            val moduleModifier = Modifier.fillMaxSize()
                .zIndex(when { isActive -> 3f; isSwitchFrom || isPrewarm -> 2f; else -> 1f })
                .offset {
                    val x = when {
                        isSwitchFrom || isSwitchIn || isPrewarm -> 0f
                        isActive -> dragX
                        else -> widthPx
                    }
                    IntOffset(x.roundToInt(), 0)
                }
            Box((if (parked) moduleModifier else moduleModifier
                .graphicsLayer {
                    when {
                        isSwitchFrom || isSwitchIn -> {
                            val p = switchProgress.value.coerceIn(0f, 1f)
                            // 多任务卡片叠放：两卡中心缩放，旧卡缩小左滑退后
                            // 变暗，新卡从右滑入放大叠上（不透明盖住旧卡）；
                            // 中途两卡约 0.93 大小左右错开，圆角+深色背景
                            // 露出叠放层次。只改图层变换属性，纹理已预合成。
                            // 卡片上浮（1.5.15）：旧缩小上移淡出退后，新
                            // scale 0.88→1 下移 14dp 上浮、透明度 0.6→1
                            shape = RectangleShape; clip = false
                            shadowElevation = 0f; translationX = 0f
                            val dy = floatDyPx
                            if (isSwitchFrom) {
                                translationY = -dy * 8f / 14f * p
                                val sc = 1f - 0.06f * p
                                scaleX = sc; scaleY = sc
                                alpha = 1f - 0.4f * p
                            } else {
                                translationY = dy * (1f - p)
                                val sc = 0.88f + 0.12f * p
                                scaleX = sc; scaleY = sc
                                alpha = 0.6f + 0.4f * p
                            }
                        }
                        isActive && openingId == m.id -> {
                            // 中心放大展开（同步 iOS）：只做 scale 0.70->1.0
                            // +淡入合成变换，无圆角裁切、无阴影（1.5.9 删旧
                            // 28dp 圆角：圆角处露出主页卡片阴影/深色底，
                            // 像软件四周一圈阴影黑边，首次打开最明显）
                            val p = openProgress.value.coerceIn(0f, 1f)
                            translationX = 0f; shadowElevation = 0f
                            translationY = floatDyPx * (1f - p)
                            scaleX = 0.88f + 0.12f * p
                            scaleY = scaleX
                            alpha = 0.6f + 0.4f * p
                            shape = RectangleShape
                            clip = false
                        }
                        else -> {
                            // 全属性复位（graphicsLayer 未赋值属性保留旧值，
                            // 退后旧卡的缩放/位移/圆角不复位会残留到下次打开）；
                            // 停靠模块 alpha=0 跳过绘制，不参与每帧合成；
                            // 预合成目标屏 alpha=1 真绘制（被当前屏遮住）
                            translationX = 0f; translationY = 0f
                            scaleX = 1f; scaleY = 1f
                            shape = RectangleShape
                            shadowElevation = 0f; clip = false
                            alpha = if (isActive || isPrewarm) 1f else 0f
                        }
                    }
                }
                .background(Color.White))) {
                when (m.id) {
                    0 -> VwmsModule(active = isActive, diagEnabled = vwmsDiag, scanSignal = scanRequest == 0,
                        onScanHandled = onVwmsScanHandled)
                    // 切换动画中先不恢复相机分析（1.5.10）：MLKit 逐帧分析
                    // 与 520ms 转场抢主线程/算力，落定后 active 才变 true
                    // 开始识别，预览画面滑动中照常显示，流程不变
                    // 打开展开动画中同样先不恢复相机分析（1.5.12 拆挂载与
                    // 动画）：预览在挂载阶段就绑好，MLKit 分析等落定再跑；
                    // 停靠时 mountCamera=false 解绑相机释放预览流（见
                    // ScanScreen），预热帧提前挂回、退后卡滑动中不解绑
                    // （防旧卡预览中途变黑），切换落定即可扫。
                    1 -> ScannerApp(active = isActive && !switching && openingId == null,
                        mountCamera = isActive || isPrewarm || isSwitchFrom)
                    2 -> YuDiaoModule()
                    3 -> HongXunModule(active = isActive, diagEnabled = hongxunDiag, scanSignal = scanRequest == 3,
                        onScanHandled = onHongxunScanHandled)
                }
            }
        }

        // 左边缘右滑回主页（跟手）；预合成/转场中禁用边缘拖动，防中途打断错位
        if (active != null && !windowEnabled && !switching && prewarmId == null) {
            Box(Modifier.width(24.dp).fillMaxHeight().zIndex(4f)
                .pointerInput(active) {
                    detectHorizontalDragGestures(
                        onDragEnd = { if (dragX > widthPx / 3) goHome() else dragX = 0f },
                        onDragCancel = { dragX = 0f }
                    ) { _, amount -> dragX = (dragX + amount).coerceIn(0f, widthPx) }
                })
        }
        // 快捷条常驻组合（1.5.10 显隐修正）：旧版预热/转场/打开展开中
        // 直接不组合，落定帧才重新组合（AnimatedVisibility+手势+计时器
        // 全部重建，拖动位置也重置回中间），重建成本正落在定格帧顿一下。
        // 现只要在软件内就常驻，动画期间只在绘制阶段 alpha=0 跳过绘制
        // （状态在 graphicsLayer lambda 里读，不触发快捷条重组），右侧
        // 84dp 透明遮罩吞掉动画期间的点按，防隐形按钮被误触/动画重入；
        // 落定时只是 alpha 回 1，无重建、无位置重置。
        if (active != null && !windowEnabled) {
            // 减常驻全屏层（1.5.12）：快捷条只占右侧 84dp，包裹层/防误触
            // 遮罩都收窄到 84dp 宽，不再各建一层全屏合成层；常驻组合与
            // alpha 显隐语义不变，位置/拖动不变。
            Box(Modifier.align(Alignment.CenterEnd).width(84.dp).fillMaxHeight()
                .zIndex(5f).graphicsLayer {
                alpha = if (switching || prewarmId != null || openingId != null) 0f else 1f
            }) {
                SideSwitcher(active = active!!,
                    onScan = onSideScan,
                    onSwitch = onSideSwitch)
            }
            if (switching || prewarmId != null || openingId != null) {
                Box(Modifier.align(Alignment.CenterEnd).width(84.dp).fillMaxHeight()
                    .zIndex(6f).pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent().changes.forEach { it.consume() }
                    }
                })
            }
        }
    }
}

@Composable
private fun HomeScreen(order: List<Int>, locked: Boolean,
                       vwmsDiag: Boolean, hongxunDiag: Boolean, windowEnabled: Boolean,
                       onWindowToggle: (Boolean) -> Unit,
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
            // 卡片阴影同步 iOS（半径 6、透明度 0.12，1.5.9）：旧 14dp/0.16
            // 太重，打开软件展开时透过半透明层成片阴影；Card 默认 elevation
            // 的第二层阴影也关掉，只留这一层轻阴影，玻璃边框保留
            Card(Modifier.fillMaxWidth().padding(vertical = 7.dp)
                .shadow(6.dp, RoundedCornerShape(20.dp),
                    ambientColor = m.color.copy(alpha = 0.12f), spotColor = m.color.copy(alpha = 0.12f))
                .border(1.2.dp,
                    Brush.linearGradient(listOf(Color.White.copy(alpha = 0.95f),
                        m.color.copy(alpha = 0.35f), Color.White.copy(alpha = 0.25f))),
                    RoundedCornerShape(20.dp))
                .clickable { onOpen(id) },
                shape = RoundedCornerShape(20.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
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
        Text("仓储工作台安卓 1.5.15 正式版", color = Color.Gray, fontSize = 12.sp,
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
                            Text("窗口化模式")
                            Text("默认关闭，打开后四模块小窗口可拖动缩放", fontSize = 12.sp, color = Color.Gray)
                        }
                        Switch(checked = windowEnabled, onCheckedChange = onWindowToggle)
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

    // 单个计时器（1.5.10）：旧版两个 LaunchedEffect(expanded) 并行，
    // 展开时一个跑 3 秒收起、一个跑吸附回界，拖动 expandTick 还反复
    // 重启收起计时。合并为一个 effect：展开先吸附回合法范围（把手拖
    // 到极端位置再展开，展开条比把手高可能出屏），再计 3 秒自动收起；
    // 拖动重置计时语义不变，同一时刻只有一个计时在跑。
    LaunchedEffect(expanded, expandTick) {
        if (expanded) {
            val bound = boundFor(true)
            if (offsetAnim.value !in -bound..bound) {
                session.settleJob?.cancel()
                session.settleJob = scope.launch {
                    offsetAnim.animateTo(offsetAnim.value.coerceIn(-bound, bound),
                        spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow))
                }
            }
            delay(3000); expanded = false
        }
    }

    val barDragModifier = Modifier.pointerInput(Unit) {
        detectDragGestures(
            onDragStart = { onBarDragStart() },
            onDragEnd = { onBarDragEnd() },
            onDragCancel = { onBarDragCancel() }
        ) { change, _ -> onBarDrag(change) }
    }

    Box(Modifier.width(84.dp).fillMaxHeight().zIndex(5f), contentAlignment = Alignment.CenterEnd) {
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
