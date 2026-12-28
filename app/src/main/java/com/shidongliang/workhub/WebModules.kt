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
    try{ el.value=''; el.dispatchEvent(new Event('input',{bubbles:true})); }catch(e){}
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
    if(texts.indexOf(t)>=0 && whVisible(els[i])){ var chain=[els[i]]; var cur=els[i];
      for(var lv=0;lv<4&&cur.parentElement;lv++){cur=cur.parentElement;chain.push(cur);}
      chain.forEach(function(el){ var r=el.getBoundingClientRect(); var x=r.left+r.width/2, y=r.top+r.height/2;
        ['pointerdown','mousedown','touchstart','pointerup','mouseup','touchend','click'].forEach(function(type){
          var ev; try{ ev=new PointerEvent(type,{bubbles:true,cancelable:true,clientX:x,clientY:y,pointerId:1}); }catch(e){ ev=new MouseEvent(type,{bubbles:true,cancelable:true,clientX:x,clientY:y}); }
          el.dispatchEvent(ev);});
        if(el.click) el.click(); });
      return true; }
  }
  return false;
}
// VIN 输入框判定（对齐 iOS 1.6.6）：placeholder/属性含 VIN 或车架，
// uni-app 内层 input 无 placeholder 时看祖先组件的占位文字（限高防整表误判）。
function whVinHint(node){
  if(!node || !node.getAttribute) return '';
  var t='';
  ['placeholder','aria-label','name','id','title','data-placeholder'].forEach(function(a){
    t+=' '+(node.getAttribute(a)||'');
  });
  return t.toUpperCase();
}
function whIsVinInput(el){
  if(!el || (el.tagName!=='INPUT' && el.tagName!=='TEXTAREA')) return false;
  if(el.disabled || el.readOnly) return false;
  var hint=whVinHint(el);
  if(/库区|库道|库位|请选择/.test(hint)) return false;
  if(hint.indexOf('VIN')>=0 || hint.indexOf('车架')>=0) return true;
  var cur=el.parentElement;
  for(var depth=0; depth<6 && cur; depth++){
    if(whVinHint(cur).indexOf('VIN')>=0) return true;
    var r=cur.getBoundingClientRect ? cur.getBoundingClientRect() : null;
    if(r && r.height>0 && r.height<=160){
      var phEl=cur.querySelector ? cur.querySelector('.uni-input-placeholder, [class*="placeholder"]') : null;
      var phText=phEl ? ((phEl.innerText||phEl.textContent||'')+'') : '';
      if(phText.toUpperCase().indexOf('VIN')>=0 || phText.indexOf('车架')>=0) return true;
      var txt=((cur.innerText||cur.textContent||'')+'').trim();
      if(txt.length<=80 && !/目的库|库区|库道|库位|请选择/.test(txt)
          && (txt.toUpperCase().indexOf('VIN')>=0 || txt.indexOf('车架号')>=0)) return true;
    }
    cur=cur.parentElement;
  }
  return false;
}
// 只找真正的 VIN 框填值，不兜底到任意可见框（防填进目的库区/库位）。
function whFindVinInput(){
  var inputs=[].slice.call(document.querySelectorAll('input, textarea'));
  var vin=inputs.filter(function(i){ return whIsVinInput(i); });
  return vin.find(function(i){ return whVisible(i); }) || vin[0] || null;
}
// 目的库区/库道/库位/请选择等区域：不激活扫码、不自动填（iOS 1.6.4）。
function whExcludedTap(target, cy){
  var rc=target;
  for(var rd=0; rd<4 && rc; rd++){
    var rr=rc.getBoundingClientRect ? rc.getBoundingClientRect() : null;
    if(rr && rr.height>0 && rr.height<=90){
      var rowText=((rc.innerText||rc.textContent||'')+'').replace(/\s+/g,'');
      if(rowText.length<=80 && /目的库|库区|库道|库位|请选择/.test(rowText)) return true;
      break;
    }
    rc=rc.parentElement;
  }
  var words=['电检库位','目的库区','目的库道','目的库位','库区','库道','库位','请选择'];
  var els=document.querySelectorAll('div, span, label, p, text');
  for(var i=0;i<els.length;i++){
    var lt=((els[i].textContent||'')+'').replace(/\s+/g,'').replace(/^\*/,'');
    if(words.indexOf(lt)<0) continue;
    var lr=els[i].getBoundingClientRect();
    if(lr.height>0 && Math.abs((lr.top+lr.bottom)/2 - cy) < 40) return true;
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
    wv.isNestedScrollingEnabled = true
    wv.overScrollMode = android.view.View.OVER_SCROLL_IF_CONTENT_SCROLLS
    wv.webChromeClient = object : WebChromeClient() {
        override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
            request.grant(request.resources)
        }
    }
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
        // 对齐 iOS：填入前记录已有按钮，只点填入后新出现的 选择→开始驳运，无弹窗点新确认，每种一次
        eval("""(function(){ $JS_FILL_INTO
          var lockKey='$vin6|'+location.hash;
          if(window.__whFillLock===lockKey && Date.now()-(window.__whFillAt||0)<20000) return;
          window.__whFillLock=lockKey; window.__whFillAt=Date.now();
          var el=whFindVinInput();
          if(!el) return;
          var pre={};
          document.querySelectorAll('button,div,span,a').forEach(function(b){
            var t=(b.innerText||'').trim();
            if(['确认','选择','开始驳运'].indexOf(t)>=0) pre[t]=(pre[t]||0)+1;});
          if(el.value!=='$vin6') whFillInto(el, '$vin6');
          var clicked={}, waited=0, lastAct=0;
          var timer=setInterval(function(){
            waited+=200; var acted=false;
            function tryClick(name){
              if(clicked[name]) return false;
              var cands=[];
              document.querySelectorAll('button,div,span,a').forEach(function(b){
                if((b.innerText||'').trim()===name){ var r=b.getBoundingClientRect(); if(r.width>0&&r.height>0) cands.push(b); }});
              if(cands.length>0){ var cb=cands[cands.length-1];
              var chain=[cb]; var cur=cb;
              for(var lv=0;lv<4&&cur.parentElement;lv++){cur=cur.parentElement;chain.push(cur);}
              chain.forEach(function(el){
                var r=el.getBoundingClientRect(); var x=r.left+r.width/2, y=r.top+r.height/2;
                ['pointerdown','mousedown','touchstart','pointerup','mouseup','touchend','click'].forEach(function(type){
                  var ev; try{ ev=new PointerEvent(type,{bubbles:true,cancelable:true,clientX:x,clientY:y,pointerId:1}); }catch(e){ ev=new MouseEvent(type,{bubbles:true,cancelable:true,clientX:x,clientY:y}); }
                  el.dispatchEvent(ev);});
                if(el.click) el.click();
              }); clicked[name]=true; return true; }
              return false;
            }
            if(tryClick('选择')) acted=true;
            else if(clicked['选择'] && document.body.innerText.indexOf('结束驳运')<0 && tryClick('开始驳运')) acted=true;
            else if(!clicked['选择'] && tryClick('确认')) acted=true;
            if(acted) lastAct=waited;
            if(clicked['开始驳运'] || waited>10000 || (waited-lastAct>3500 && (clicked['确认']||clicked['选择'])) || (!clicked['确认']&&!clicked['选择']&&waited>3000)) clearInterval(timer);
          },200);
        })();""")
    }
    fun gotoShortcut(parent: String, child: String, after: (() -> Unit)? = null) {
        scope.launch {
            eval("(function(){ $JS_FILL_INTO whClickText(['$parent']); })();")
            repeat(12) {
                delay(600)
                var done = false
                webView.evaluateJavascript(
                    "(function(){ $JS_FILL_INTO return whClickText(['$child','${child.replace("（", "(").replace("）", ")")}']); })();"
                ) { r -> done = r == "true" }
                delay(300)
                if (done) { after?.invoke(); return@launch }
            }
        }
    }

    LaunchedEffect(Unit) {
        webView.addJavascriptInterface(WhBridge(context, "vwms",
            onScan = { scanning = true }, onEvent = { name ->
                pendingChain = when (name) { "offline" -> "下线驳运"; "inbound" -> "入库驳运"; else -> null }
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
                  var lines=t.split(/\r?\n/).map(function(x){return x.trim();}).filter(Boolean);
                  var rel=[]; for(var n=0;n<lines.length;n++) if(lines[n].indexOf('扫描成功')>=0) rel.push(lines.slice(n,n+8).join('|'));
                  window.__whSig=rel.join('||');
                  document.querySelectorAll('div,span,p,li,td,section').forEach(function(el){
                    var et=(el.innerText||'').replace(/\s+/g,'');
                    if(et.indexOf('扫描成功')<0||et.length>240) return;
                    var childHas=false;
                    for(var ch=0;ch<el.children.length;ch++) if(((el.children[ch].innerText||'').replace(/\s+/g,'')).indexOf('扫描成功')>=0) childHas=true;
                    if(!childHas) el.setAttribute('data-wh-old','1');});
                  WhBridge.event(t.indexOf('下线扫描')>=0?'offline':(t.indexOf('入库扫描')>=0?'inbound':'other'));
                })();""")
                fillAndConfirm(lastVin6)
                scope.launch {
                    // 轮询成功提示最多 12 秒，成功后退管理再进驳运自动填
                    var done = false
                    repeat(20) {
                        if (!done) {
                            delay(500)
                            var success = false
                            webView.evaluateJavascript(
                                "(function(){ var t=document.body.innerText||''; var lines=t.split(/\\r?\\n/).map(function(x){return x.trim();}).filter(Boolean); var rel=[]; for(var n=0;n<lines.length;n++) if(lines[n].indexOf('扫描成功')>=0) rel.push(lines.slice(n,n+8).join('|')); var sig=rel.join('||'); if(sig && sig!==window.__whSig) return true; if(sig.toUpperCase().indexOf('$lastVin6')>=0 && sig!==window.__whSig) return true; var f=false; document.querySelectorAll('div,span,p,li,td,section').forEach(function(el){ var et=(el.innerText||'').replace(/\\s+/g,''); if(et.indexOf('扫描成功')<0||et.length>240) return; var childHas=false; for(var ch=0;ch<el.children.length;ch++) if(((el.children[ch].innerText||'').replace(/\\s+/g,'')).indexOf('扫描成功')>=0) childHas=true; if(!childHas && !el.getAttribute('data-wh-old')) f=true; }); return f; })();"
                            ) { r -> success = r == "true" }
                            delay(200)
                            if (success && pendingChain != null) {
                                done = true
                                val parent = if (pendingChain == "下线驳运") "下线管理" else "入库管理"
                                val child = pendingChain!!
                                pendingChain = null
                                gotoShortcut(parent, child) { fillAndConfirm(lastVin6) }
                            }
                        }
                    }
                    if (!done) {
                        val child = pendingChain ?: "下线驳运"
                        val parent = if (child == "下线驳运") "下线管理" else "入库管理"
                        pendingChain = null
                        gotoShortcut(parent, child) { fillAndConfirm(lastVin6) }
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

// 上汽（对齐 iOS 1.6.6）：只在真实点按 VIN 输入框时开扫码（无 focusin 触发），
// 目的库区/库道/库位/请选择区域不激活；扫码只填后 6 位（原生侧截取）。
const val VWMS_TAP_JS = """
(function(){
  if(window.__whVwmsTap) return; window.__whVwmsTap=true;
  var lastScanAt=0;
  document.addEventListener('click', function(e){
    if(e && !e.isTrusted) return;
    var el=e.target;
    if(!whIsVinInput(el)) return;
    var cy=(typeof e.clientY==='number') ? e.clientY
      : (el.getBoundingClientRect().top+el.getBoundingClientRect().bottom)/2;
    if(whExcludedTap(el, cy)) return;
    e.preventDefault(); e.stopPropagation(); el.blur();
    if(Date.now()-lastScanAt<800) return;
    lastScanAt=Date.now();
    WhBridge.scan();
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
                  var el=whFindVinInput();
                  if(el) whFillInto(el, '$vin');
                })();""")
            }
        }
    }
}

// 鸿讯（对齐 iOS 1.6.4–1.6.6）：只有 VIN 框右侧红框区（右 28%）点按开扫码；
// 左侧点进 VIN 输入框才自动填上次完整 VIN（无上次则取页面上方 17 位，移车待检）；
// 目的库区/库道/库位/请选择/电检库位区域不激活不填；同一 VIN 3 秒内只自动填一次；
// 自动输入只在真实点按（touchend）时触发，无 focusin 触发。
const val HONGXUN_TAP_JS = """
(function(){
  if(window.__whHxTap) return; window.__whHxTap=true;
  var lastAutoFillAt=0, lastAutoFillVin='', lastScanAt=0;
  function labelBand(word, cy){
    var els=document.querySelectorAll('div, span, label, p, text');
    for(var i=0;i<els.length;i++){
      var lt=((els[i].textContent||'')+'').replace(/\s+/g,'').replace(/^\*/,'');
      if(lt!==word) continue;
      var lr=els[i].getBoundingClientRect();
      if(lr.height>0 && Math.abs((lr.top+lr.bottom)/2 - cy) < 40) return true;
    }
    return false;
  }
  function vinInputInBand(cy){
    var inputs=document.querySelectorAll('input, textarea');
    for(var i=0;i<inputs.length;i++){
      if(!whIsVinInput(inputs[i])) continue;
      var r=inputs[i].getBoundingClientRect();
      if(r.height>0 && cy>=r.top-30 && cy<=r.bottom+30) return inputs[i];
    }
    return null;
  }
  function placeholderInBand(cy){
    var cand=document.querySelectorAll('div, span, uni-input, input');
    for(var i=0;i<cand.length;i++){
      var ctxt=((cand[i].textContent||'')+'').replace(/\s+/g,'');
      var cph=((cand[i].getAttribute && cand[i].getAttribute('placeholder'))||'');
      if(ctxt.indexOf('请输入VIN')<0 && cph.indexOf('VIN')<0) continue;
      var cr=cand[i].getBoundingClientRect();
      if(cr.height>0 && cr.height<=100 && cy>=cr.top-30 && cy<=cr.bottom+30) return true;
    }
    return false;
  }
  // 点按真正落进的 VIN 输入框（uni-app 点中占位 div 时向上找同容器 input）
  function tappedVinInput(el){
    var cur=el;
    for(var depth=0; depth<6 && cur; depth++){
      if(whIsVinInput(cur)) return cur;
      var r=cur.getBoundingClientRect ? cur.getBoundingClientRect() : null;
      if(r && r.height>0 && r.height<=160 && cur.querySelectorAll){
        var inputs=cur.querySelectorAll('input, textarea');
        for(var i=0;i<inputs.length;i++) if(whIsVinInput(inputs[i])) return inputs[i];
      }
      cur=cur.parentElement;
    }
    return null;
  }
  var touchStartAt=0;
  document.addEventListener('touchstart', function(){ touchStartAt=Date.now(); }, true);
  document.addEventListener('touchend', function(e){
    if(e && !e.isTrusted) return;
    if(Date.now()-touchStartAt>600) return;
    var touch=e.changedTouches && e.changedTouches[0];
    if(!touch) return;
    var cx=touch.clientX, cy=touch.clientY;
    var el=document.elementFromPoint(cx, cy) || e.target;
    if(whExcludedTap(el, cy)) return;
    var bandInput=vinInputInBand(cy);
    var scanRow=labelBand('扫VIN码', cy);
    var redBox=cx >= window.innerWidth * 0.72;
    if(!bandInput && !scanRow && !(redBox && placeholderInBand(cy))) return;
    if(redBox){
      e.preventDefault(); e.stopPropagation();
      if(el && el.blur) el.blur();
      if(Date.now()-lastScanAt<800) return;
      lastScanAt=Date.now();
      WhBridge.scan();
      return;
    }
    // 左侧：点进 VIN 输入框（或移车待检扫VIN码行）才自动填，其它位置不填
    var target=tappedVinInput(el);
    if(!target && scanRow) target=bandInput;
    if(!target) return;
    var pm=((document.body.innerText||'')+'').match(/[A-HJ-NPR-Z0-9]{17}/g) || [];
    var uniq=[...new Set(pm)];
    var fillVin=uniq.length===1 ? uniq[0] : (window.__whLastVin || '');
    if(!fillVin) return;
    e.preventDefault(); e.stopPropagation();
    if(fillVin===lastAutoFillVin && Date.now()-lastAutoFillAt<3000) return;
    lastAutoFillVin=fillVin; lastAutoFillAt=Date.now();
    whFillInto(target, fillVin);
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
