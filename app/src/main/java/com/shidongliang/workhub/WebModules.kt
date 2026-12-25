package com.shidongliang.workhub

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// 网页模块：上汽仓储 / 鸿讯物流 / 荣威预调表。只做网页容器 + 原生扫码填值，
// 不调用任何接口；账号密码 Ws 自己输入，登录成功后存本机加密存储自动登录。

/** 网页里共用的填值：真实编辑（execCommand insertText）让 Vue/uni-app 表单模型更新，
 *  只改 value 保存会转圈（iOS 教训）；再派发组件事件兜底。 */
const val JS_FILL_INTO = """
function whFillInto(el, v){
  try{
    el.focus();
    try{ el.select(); }catch(e){}
    var ok=false;
    try{ ok=document.execCommand('insertText', false, v); }catch(e){}
    if(!ok || el.value!==v){
      var proto = el.tagName==='TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      var setter = Object.getOwnPropertyDescriptor(proto,'value');
      if(setter && setter.set) setter.set.call(el, v); else el.value=v;
    }
    ['input','change'].forEach(function(t){
      el.dispatchEvent(new Event(t,{bubbles:true}));
      var node=el;
      for(var i=0;i<4 && node;i++){
        try{ node.dispatchEvent(new CustomEvent(t,{bubbles:true,detail:{value:v}})); }catch(e){}
        node=node.parentElement;
      }
    });
    el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',bubbles:true}));
    el.dispatchEvent(new KeyboardEvent('keyup',{key:'Enter',bubbles:true}));
    el.blur();
  }catch(e){}
}
function whVisible(el){
  if(!el) return false;
  var r=el.getBoundingClientRect();
  return r.width>0 && r.height>0 && r.bottom>0 && r.top<window.innerHeight;
}
function whClickText(texts){
  var els=document.querySelectorAll('button,a,div,span,li');
  for(var i=0;i<els.length;i++){
    var t=(els[i].innerText||'').trim();
    if(texts.indexOf(t)>=0 && whVisible(els[i])){ els[i].click(); return true; }
  }
  return false;
}
"""

/** 登录捕获+自动登录：手动登录成功（离开登录页）后才存；有保存凭据且在登录页则填入点登录，
 *  每页最多点 3 次防锁定；有验证码输入框时只填账号密码不点，等 Ws 手动输验证码。 */
fun jsLogin(slot: String, cred: Pair<String, String>?): String {
    val u = cred?.first?.replace("\\", "\\\\")?.replace("'", "\\'") ?: ""
    val p = cred?.second?.replace("\\", "\\\\")?.replace("'", "\\'") ?: ""
    return """
(function(){
  if(window.__whLogin) return; window.__whLogin=true;
  var savedU='$u', savedP='$p';
  function pwInput(){ return document.querySelector('input[type=password]'); }
  function userInput(){
    var pw=pwInput(); if(!pw) return null;
    var inputs=[].slice.call(document.querySelectorAll('input'));
    var before=inputs.filter(function(i){ return i!==pw && i.type!=='password' &&
      (i.compareDocumentPosition(pw)&4); });
    return before.length?before[before.length-1]:inputs.find(function(i){return i!==pw;});
  }
  function captchaInput(){
    return [].slice.call(document.querySelectorAll('input')).find(function(i){
      var ph=(i.placeholder||'')+(i.name||'');
      return /验证码|captcha|code/i.test(ph) && i.type!=='password';
    });
  }
  document.addEventListener('click', function(e){
    var t=(e.target.innerText||'').trim();
    if(t==='登录' || t==='登 录' || t==='Login'){
      var pw=pwInput(), un=userInput();
      if(pw && un && pw.value && un.value){
        window.__whPending={u:un.value,p:pw.value};
        setTimeout(function(){
          if(!pwInput() && window.__whPending){
            WhBridge.cred(window.__whPending.u, window.__whPending.p);
            window.__whPending=null;
          }
        }, 4000);
      }
    }
  }, true);
  var tries=0;
  var timer=setInterval(function(){
    var pw=pwInput();
    if(!pw){ clearInterval(timer); return; }
    if(!savedU || tries>=3) return;
    var un=userInput(); if(!un) return;
    if(!un.value) whFillInto(un, savedU);
    if(!pw.value) whFillInto(pw, savedP);
    if(captchaInput()){ return; }
    tries++;
    setTimeout(function(){ whClickText(['登录','登 录','Login']); }, 400);
  }, 1200);
  setTimeout(function(){ clearInterval(timer); }, 30000);
})();
"""
}

class WhBridge(
    private val context: Context,
    private val slot: String,
    private val onScan: () -> Unit,
    private val onEvent: (String) -> Unit
) {
    @JavascriptInterface fun scan() { onScan() }
    @JavascriptInterface fun cred(u: String, p: String) { CredentialVault.save(context, slot, u, p) }
    @JavascriptInterface fun event(name: String) { onEvent(name) }
}

@SuppressLint("SetJavaScriptEnabled")
fun makeWebView(context: Context, desktopUa: Boolean = false): WebView {
    val wv = WebView(context)
    wv.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = true
        cacheMode = WebSettings.LOAD_DEFAULT
        useWideViewPort = true
        loadWithOverviewMode = true
        builtInZoomControls = false
        mediaPlaybackRequiresUserGesture = false
        if (desktopUa) userAgentString =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15"
    }
    CookieManager.getInstance().setAcceptCookie(true)
    CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
    wv.webChromeClient = WebChromeClient()
    return wv
}

/** 上汽仓储：点 VIN 框开扫码，填后 6 位，自动点「确认」；入库/下线扫描成功进对应驳运。 */
@Composable
fun VwmsModule(active: Boolean, scanSignal: Boolean, onScanHandled: () -> Unit) {
    val context = LocalContext.current
    var scanning by remember { mutableStateOf(false) }
    var showShortcuts by remember { mutableStateOf(false) }
    var pendingChain by remember { mutableStateOf<String?>(null) } // 入库驳运/下线驳运
    var lastVin6 by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val webView = remember { makeWebView(context) }

    fun eval(js: String) { webView.post { webView.evaluateJavascript(js, null) } }
    fun fillAndConfirm(vin6: String) {
        eval("""(function(){ $JS_FILL_INTO
          var inputs=[].slice.call(document.querySelectorAll('input'));
          var el=inputs.find(function(i){ return /VIN|车架/i.test(i.placeholder||''); })
              || document.activeElement;
          if(!el || el.tagName!=='INPUT') el=inputs.find(function(i){ return whVisible(i); });
          if(el){ whFillInto(el, '$vin6'); }
          setTimeout(function(){ whClickText(['确认']); }, 500);
        })();""")
    }
    fun gotoShortcut(parent: String, child: String, after: (() -> Unit)? = null) {
        scope.launch {
            eval("(function(){ $JS_FILL_INTO whClickText(['$parent']); })();")
            repeat(12) {
                delay(600)
                var done = false
                webView.evaluateJavascript(
                    "(function(){ $JS_FILL_INTO return whClickText(['$child','${child.replace("（", "(").replace("）", ")")}','无计划移位']); })();"
                ) { r -> done = r == "true" }
                delay(300)
                if (done) { after?.invoke(); return@launch }
            }
        }
    }

    LaunchedEffect(Unit) {
        webView.addJavascriptInterface(WhBridge(context, "vwms",
            onScan = { scanning = true }, onEvent = { name ->
                pendingChain = when (name) { "offline" -> "下线驳运"; "inbound" -> "入库驳运"; else -> pendingChain }
            }), "WhBridge")
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                CookieManager.getInstance().flush()
                val cred = CredentialVault.load(context, "vwms")
                view.evaluateJavascript(JS_FILL_INTO + jsLogin("vwms", cred) + VWMS_TAP_JS, null)
            }
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val scheme = req.url.scheme ?: ""
                return scheme !in listOf("http", "https")
            }
        }
        webView.loadUrl("https://vwms-pv.saicmotor.com/mobile/")
    }
    LaunchedEffect(scanSignal) { if (scanSignal) { scanning = true; onScanHandled() } }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
        // 顶部工具条：快捷 / 记录 / 刷新
        Row(Modifier.align(Alignment.TopEnd).zIndex(3f).padding(top = 28.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ToolChip("快捷") { showShortcuts = true }
            ToolChip("刷新") { webView.reload() }
        }
        if (scanning) {
            NativeScanOverlay(onCancel = { scanning = false }) { vin ->
                scanning = false
                lastVin6 = vin.takeLast(6)
                saveWarehouseRecord(context, "上汽仓储", vin)
                // 当前在入库扫描/下线扫描页则成功后进对应驳运（轮询成功提示含后6位）
                eval("""(function(){ var t=document.body.innerText||'';
                  WhBridge.event(t.indexOf('下线扫描')>=0?'offline':(t.indexOf('入库扫描')>=0?'inbound':'other'));
                })();""")
                fillAndConfirm(lastVin6)
                scope.launch {
                    delay(2500)
                    var success = false
                    webView.evaluateJavascript(
                        "(function(){ var t=document.body.innerText||''; return /成功/.test(t) && t.indexOf('$lastVin6')>=0; })();"
                    ) { r -> success = r == "true" }
                    delay(400)
                    if (success && pendingChain != null) {
                        val parent = if (pendingChain == "下线驳运") "下线管理" else "入库管理"
                        gotoShortcut(parent, pendingChain!!) { fillAndConfirm(lastVin6) }
                        pendingChain = null
                    }
                }
            }
        }
    }
    if (showShortcuts) {
        AlertDialog(onDismissRequest = { showShortcuts = false },
            title = { Text("快捷") },
            text = {
                Column {
                    Text("首次手动进一次目标页后更稳。扫码填入后自动点「确认」，驳运后停留不返回。",
                        fontSize = 13.sp, color = Color.Gray)
                    Spacer(Modifier.height(8.dp))
                    val items = listOf(
                        "入库管理" to "入库扫描", "入库管理" to "入库检查",
                        "下线管理" to "下线扫描", "下线管理" to "下线驳运",
                        "入库管理" to "入库驳运", "库内管理" to "无计划移位（驳运）")
                    for ((parent, child) in items) {
                        TextButton(onClick = {
                            showShortcuts = false
                            if (child == "入库扫描") pendingChain = "入库驳运"
                            if (child == "下线扫描") pendingChain = "下线驳运"
                            gotoShortcut(parent, child)
                        }) { Text(child) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showShortcuts = false }) { Text("关闭") } })
    }
}

const val VWMS_TAP_JS = """
(function(){
  if(window.__whVwmsTap) return; window.__whVwmsTap=true;
  document.addEventListener('click', function(e){
    var el=e.target;
    if(el && el.tagName==='INPUT' && /VIN|车架/i.test(el.placeholder||'')){
      e.preventDefault(); el.blur();
      WhBridge.scan();
    }
  }, true);
})();
"""

/** 鸿讯物流：红框区（右 28%）点按扫码填完整 VIN，左侧点按自动填上次 VIN。 */
@Composable
fun HongXunModule(active: Boolean, scanSignal: Boolean, onScanHandled: () -> Unit) {
    val context = LocalContext.current
    var scanning by remember { mutableStateOf(false) }
    val webView = remember { makeWebView(context) }
    fun eval(js: String) { webView.post { webView.evaluateJavascript(js, null) } }

    LaunchedEffect(Unit) {
        webView.addJavascriptInterface(WhBridge(context, "hongxun",
            onScan = { scanning = true }, onEvent = {}), "WhBridge")
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                CookieManager.getInstance().flush()
                val cred = CredentialVault.load(context, "hongxun")
                view.evaluateJavascript(JS_FILL_INTO + jsLogin("hongxun", cred) + HONGXUN_TAP_JS, null)
            }
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val scheme = req.url.scheme ?: ""
                return scheme !in listOf("http", "https")
            }
        }
        webView.loadUrl("https://www.hongxunyun.cn/wms-app/pages/login/index?redirect=%252Fpages%252Fhome%252Findex")
    }
    LaunchedEffect(scanSignal) { if (scanSignal) { scanning = true; onScanHandled() } }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
        if (scanning) {
            NativeScanOverlay(onCancel = { scanning = false }) { vin ->
                scanning = false
                saveWarehouseRecord(context, "鸿讯物流", vin)
                eval("""(function(){ $JS_FILL_INTO
                  window.__whLastVin='$vin';
                  var inputs=[].slice.call(document.querySelectorAll('input'));
                  var el=inputs.find(function(i){ return /VIN|车架/i.test(i.placeholder||''); })
                      || inputs.find(function(i){ return whVisible(i); });
                  if(el) whFillInto(el, '$vin');
                })();""")
            }
        }
    }
}

const val HONGXUN_TAP_JS = """
(function(){
  if(window.__whHxTap) return; window.__whHxTap=true;
  function labelBand(word, cy){
    var els=document.querySelectorAll('div,span,label,text');
    for(var i=0;i<els.length;i++){
      var t=(els[i].innerText||'').trim();
      if(t.indexOf(word)>=0 && t.length<20){
        var r=els[i].getBoundingClientRect();
        if(Math.abs((r.top+r.bottom)/2 - cy) < 40) return true;
      }
    }
    return false;
  }
  document.addEventListener('touchend', function(e){
    var touch=e.changedTouches && e.changedTouches[0];
    if(!touch) return;
    var cx=touch.clientX, cy=touch.clientY;
    if(labelBand('电检库位', cy) || labelBand('库位', cy)) return;
    var vinBand = labelBand('VIN', cy) || labelBand('车架', cy) || labelBand('扫VIN码', cy);
    var el=document.elementFromPoint(cx, cy);
    var input = el && el.tagName==='INPUT' ? el : null;
    var vinInput = input && /VIN|车架/i.test(input.placeholder||'');
    if(!vinBand && !vinInput) return;
    if(cx >= window.innerWidth * 0.72){
      e.preventDefault(); e.stopPropagation();
      WhBridge.scan();
    } else if(window.__whLastVin){
      e.preventDefault(); e.stopPropagation();
      var target = vinInput ? input :
        [].slice.call(document.querySelectorAll('input')).find(function(i){
          return /VIN|车架/i.test(i.placeholder||''); });
      if(target) whFillInto(target, window.__whLastVin);
    }
  }, true);
})();
"""

/** 荣威预调表：腾讯文档，应用内微信扫码登录不跳微信，手动粘贴。 */
@Composable
fun YuDiaoModule() {
    val context = LocalContext.current
    val webView = remember { makeWebView(context, desktopUa = true) }
    LaunchedEffect(Unit) {
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                CookieManager.getInstance().flush()
            }
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val scheme = req.url.scheme ?: ""
                // weixin:// 等外部 scheme 一律拦下，登录只在应用内扫码
                return scheme !in listOf("http", "https")
            }
        }
        webView.loadUrl("https://docs.qq.com/sheet/DTnZTUGhXdHpzS01x?tab=BB08J2")
    }
    AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
}

@Composable
private fun ToolChip(text: String, onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(14.dp), color = Color.White.copy(alpha = 0.9f),
        shadowElevation = 2.dp, onClick = onClick) {
        Text(text, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
    }
}

/** 扫码记录本地保存（上汽/鸿讯共用一份，含来源）。 */
fun saveWarehouseRecord(context: Context, source: String, vin: String) {
    try {
        val prefs = context.getSharedPreferences("workhub_records", Context.MODE_PRIVATE)
        val old = prefs.getString("list", "") ?: ""
        val line = System.currentTimeMillis().toString() + "|" + source + "|" + vin
        val lines = (listOf(line) + old.split("\n").filter { it.isNotEmpty() }).take(1000)
        prefs.edit().putString("list", lines.joinToString("\n")).apply()
    } catch (e: Exception) { }
}
