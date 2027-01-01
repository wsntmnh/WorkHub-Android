package com.shidongliang.workhub

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.Toast
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// 网页模块：上汽仓储 / 鸿讯物流 / 荣威预调表。只做网页容器 + 原生扫码填值
//（预调表扫码搜索兜底只读 GET 腾讯文档 dop-api 取 A 列整行，不改表）；
// 账号密码 Ws 自己输入，登录成功后存本机加密存储自动登录。

/** 网页里共用的填值：真实编辑（execCommand insertText）让 Vue/uni-app 表单模型更新，
 *  只改 value 保存会转圈（iOS 教训）；再派发组件事件兜底。 */
const val JS_HIDE_TOAST = """
(function(){if(window.__whHideToast)return;window.__whHideToast=true;var st=document.createElement('style');st.textContent='.van-toast,.uni-toast,.uni-simple-toast,.el-message,.ant-message,.toast,.Toast,[class*="-toast"],[class*="Toast"]{color:transparent!important;background:transparent!important;box-shadow:none!important;pointer-events:none!important}.van-toast *,.uni-toast *,.el-message *,.ant-message *{color:transparent!important;background:transparent!important}';(document.head||document.documentElement).appendChild(st);function hide(){var els=document.querySelectorAll('div,span,p');for(var i=0;i<els.length;i++){var e=els[i],t=(e.textContent||'').replace(/\s+/g,'');if(t==='操作成功'||t==='提交成功'||t==='保存成功'||t==='成功'||t.indexOf('已自动填入')===0||t.indexOf('已填入')===0){var r=e.getBoundingClientRect();if(r.width>0&&r.width<420&&r.height>0&&r.height<160){var box=e;for(var k=0;k<3&&box.parentElement;k++){var pr=box.parentElement.getBoundingClientRect();if(pr.width<460&&pr.height<200)box=box.parentElement;else break;}box.style.setProperty('color','transparent','important');box.style.setProperty('background','transparent','important');box.style.setProperty('box-shadow','none','important');box.style.setProperty('pointer-events','none','important');}}}}hide();try{new MutationObserver(hide).observe(document.documentElement,{childList:true,subtree:true});}catch(e){}})();
"""
const val JS_FILL_INTO = """
function whFillInto(el, v, noBlur){
  try{
    try{ el.setAttribute('inputmode','none'); }catch(e){}
    var proto = el.tagName==='TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    var setter = Object.getOwnPropertyDescriptor(proto,'value');
    if(setter && setter.set) setter.set.call(el, v); else el.value=v;
    el.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:v}));
    try{ el.blur(); if(document.activeElement) document.activeElement.blur(); }catch(e){}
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
    if(texts.some(function(x){return t===x||t.indexOf(x)>=0;}) && t.length<=30 && whVisible(els[i])){ var chain=[els[i]]; var cur=els[i];
      for(var lv=0;lv<4&&cur.parentElement;lv++){cur=cur.parentElement;chain.push(cur);}
      chain.forEach(function(el){ var r=el.getBoundingClientRect(); var x=r.left+r.width/2, y=r.top+r.height/2;
        ['pointerdown','pointerup','click'].forEach(function(type){
          var ev; try{ ev=new PointerEvent(type,{bubbles:true,cancelable:true,clientX:x,clientY:y,pointerId:1}); }catch(e){ ev=new MouseEvent(type,{bubbles:true,cancelable:true,clientX:x,clientY:y}); }
          el.dispatchEvent(ev);}); });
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


// 鸿讯填入后自动搜索（同步 iOS 1.7.22，1.5.13 补入库/出库任务页）：
// 同行「搜索/查询」点一次；无按钮时，搜索/查询形态框、入库/出库任务页、
// 或全页单输入框填完整 VIN 且无提交/保存/确认按钮的页面，发 Enter/confirm
// 一轮（入库任务页只有一个全宽框、无搜索按钮，旧条件在此页停住）；
// 再等新出现且关联本次 VIN 的「确认」点一次；
// 同框同 VIN 2.5 秒去重（扫码/左点共享），不点提交/保存。
const val JS_HX_AUTO = """
function whHxDiag(msg){ if(window.__whDiagEnabled){ try{ WhBridge.event('diag:'+msg); }catch(e){} } }
// 鸿讯库位框排除（1.5.14，只改鸿讯，不动上汽共用的 whExcludedTap）：
// 入库确认弹窗「实际库位」下拉漏排除——旧词表只有精确「库位」等标签、
// 行判定在第一个小祖先（下拉框本身）处 break，爬不到含「实际库位」标签的行，
// 点下拉右半部落进红框区误开扫码/误填。修法：鸿讯专属判定，
// ①目标/祖先属性含实际库位/目的库区/库道/库位/电检库位，或目标 placeholder 含请选择；
// ②祖先是 picker/select/dropdown/cascader 下拉控件（含打开的选项列表）；
// ③向上爬行容器（不 break）：高<=120 且文含库位类标签、且容器内无 VIN 输入框；
// ④弹窗（popup/dialog/modal/sheet/overlay）内文含库位类标签的非 VIN 点按
//   （弹窗按钮也透传原生，不扫不填）；
// ⑤同高标签带：实际库位等标签（旧词表漏实际库位）与点按同行。
// 真 VIN 输入框永不排除，鸿讯 VIN 框扫码/左点填入与 1.5.13 自动确认不回归；
// 排除时点按不 preventDefault，透传网页原生下拉选择，不弹键盘、不误填 VIN。
function whHxExcludedTap(target, cy){
  if(!target) return false;
  if(typeof whIsVinInput==='function' && whIsVinInput(target)) return false;
  if(typeof whExcludedTap==='function' && whExcludedTap(target, cy)) return true;
  var labelRe=/(实际库位|目的库区|目的库道|目的库位|电检库位|库区|库道|库位)/;
  var cur=target;
  for(var d=0; d<9 && cur && cur!==document.body; d++){
    var hint='';
    if(cur.getAttribute){
      ['placeholder','aria-label','name','id','title','data-placeholder','data-label']
        .forEach(function(a){ hint+=' '+(cur.getAttribute(a)||''); });
    }
    if(labelRe.test(hint)) return true;
    if(d===0 && hint.indexOf('请选择')>=0) return true;
    var cls=' '+(((cur.className && cur.className.baseVal!==undefined)
      ? cur.className.baseVal : cur.className)||'')+' ';
    if(/(^|[-_\s])(picker|select|dropdown|cascader)([-_\s]|$)/.test(cls)) return true;
    var r=cur.getBoundingClientRect ? cur.getBoundingClientRect() : null;
    if(r && r.height>0){
      var txt=((cur.innerText||cur.textContent||'')+'').replace(/\s+/g,'');
      if(labelRe.test(txt)){
        if(r.height<=120 && txt.length<=140){
          var hasVin=false;
          if(cur.querySelectorAll){
            var ins=cur.querySelectorAll('input, textarea');
            for(var i=0;i<ins.length;i++)
              if(whIsVinInput(ins[i])){ hasVin=true; break; }
          }
          if(!hasVin) return true;
        }
        if(txt.length<=900
           && /(^|[-_\s])(popup|dialog|modal|sheet|overlay)([-_\s]|$)/.test(cls))
          return true;
      }
    }
    cur=cur.parentElement;
  }
  var els=document.querySelectorAll('div, span, label, p, text');
  for(var j=0;j<els.length;j++){
    var lt=((els[j].textContent||'')+'').replace(/\s+/g,'')
      .replace(/^\*/,'').replace(/[:：]$/,'');
    if(lt.length>9) continue;
    if(!/^(实际库位|目的库区|目的库道|目的库位|电检库位|库区|库道|库位)/.test(lt))
      continue;
    var lr=els[j].getBoundingClientRect();
    if(lr.height>0 && lr.height<=80
       && Math.abs((lr.top+lr.bottom)/2 - cy) < 40) return true;
  }
  return false;
}
// 入库确认弹窗守卫（1.5.15 同步 iOS 1.7.44，只改鸿讯）：弹窗可见
// （入库确认+实际库位+确认入库同屏）时禁止填车架号/自动搜索/自动确认，
// 只选实际库位+手动确认入库；弹窗外原自动填+搜索保留。
function whHxInboundConfirmOpen(){
  var need={'入库确认':0,'实际库位':0,'确认入库':0};
  var els=document.querySelectorAll('div,span,p,button,a,uni-button,label');
  for(var i=0;i<els.length;i++){
    var t=((els[i].innerText||els[i].textContent||'')+'').replace(/\s+/g,'');
    if(!(t in need)) continue;
    var r=els[i].getBoundingClientRect();
    // 1.5.24：须真可见（在视口内、非透明）才算弹窗打开。uni 弹窗常
    // 预渲染在 DOM 里靠 opacity/位移隐藏，只看宽高会把隐藏弹窗误判
    // 成已打开，入库任务页填完 VIN 被守卫挡住不自动确认。
    if(r.width<=0||r.height<=0) continue;
    if(r.bottom<=0||r.top>=(window.innerHeight||0)
       ||r.right<=0||r.left>=(window.innerWidth||0)) continue;
    try{ var cs=getComputedStyle(els[i]);
      if(cs.display==='none'||cs.visibility==='hidden'
         ||parseFloat(cs.opacity||'1')===0) continue; }catch(e){}
    need[t]=1;
  }
  return need['入库确认']&&need['实际库位']&&need['确认入库'];
}
function whHxAfterFill(target, v){
  if(whHxInboundConfirmOpen()){ whHxDiag('入库确认弹窗：不填不搜'); return; }
  function norm(t){ return ((t||'')+'').replace(/\s+/g,''); }
  function tap(el){ var r=el.getBoundingClientRect(), x=r.left+r.width/2, y=r.top+r.height/2;
    var ev; try{ ev=new PointerEvent('click',{bubbles:true,cancelable:true,clientX:x,clientY:y,pointerId:1}); }
    catch(e){ ev=new MouseEvent('click',{bubbles:true,cancelable:true,clientX:x,clientY:y}); }
    el.dispatchEvent(ev); }
  function confirms(){ var out=[];
    document.querySelectorAll('button,a,[role="button"],div,span,uni-button').forEach(function(el){
      if(norm(el.innerText||el.textContent||'')!=='确认') return;
      var r=el.getBoundingClientRect(); if(r.width>0&&r.height>0) out.push(el); });
    return out; }
  function sig(el){ var r=el.getBoundingClientRect();
    return Math.round(r.left/4)+','+Math.round(r.top/4)+','+Math.round(r.width/4)+','+Math.round(r.height/4); }
  var pre=confirms(), preSigs=pre.map(sig), startHref=location.href;
  function findSearch(){
    var tr=target.getBoundingClientRect(); if(!tr||tr.width<=0) return null;
    var tcy=(tr.top+tr.bottom)/2, best=null, bestScore=99, bestArea=0;
    document.querySelectorAll('button,a,[role="button"],div,span,uni-button').forEach(function(el){
      if(el===target) return;
      var txt=norm(el.innerText||el.textContent||'');
      if(txt!=='搜索'&&txt!=='查询') return;
      var r=el.getBoundingClientRect();
      if(r.width<=0||r.height<=0||r.width>200||r.height>90) return;
      var score=99;
      if(Math.abs((r.top+r.bottom)/2-tcy)<=Math.max(26,tr.height*0.7)
         && r.left>=tr.right-8 && r.left-tr.right<=200) score=(txt==='搜索'?0:1);
      else { var cur=target.parentElement;
        for(var d=0;d<5&&cur;d++){ var cr=cur.getBoundingClientRect?cur.getBoundingClientRect():null;
          var cnt=0; if(cur.querySelectorAll) cur.querySelectorAll('input,textarea').forEach(function(i){ if((i.type||'').toLowerCase()!=='hidden') cnt++; });
          if(cr&&cr.height>0&&cr.height<=260&&cnt===1&&cur.contains(el)){ score=(txt==='搜索'?2:3); break; }
          cur=cur.parentElement; } }
      if(score>=99) return;
      var area=r.width*r.height;
      if(!best||score<bestScore||(score===bestScore&&area<bestArea)){ best=el; bestScore=score; bestArea=area; }
    });
    return best;
  }
  function searchLike(){
    if((target.type||'').toLowerCase()==='search') return true;
    if(/搜索|查询/.test(whVinHint(target))) return true;
    var cur=target.parentElement;
    for(var d=0;d<4&&cur;d++){ if(/搜索|查询/.test(whVinHint(cur))) return true; cur=cur.parentElement; }
    return false;
  }
  function isFullVin(){ return /^[A-HJ-NPR-Z0-9]{17}$/i.test(v); }
  function rendered(el){
    if(!el) return false;
    var r=el.getBoundingClientRect();
    if(r.width<=0||r.height<=0) return false;
    // 1.5.24：视口外/透明的预渲染元素不算可见（隐藏弹窗里的
    // 提交/保存/确认按钮曾误挡单框判定，填完不发 Enter）
    if(r.bottom<=0||r.top>=(window.innerHeight||0)
       ||r.right<=0||r.left>=(window.innerWidth||0)) return false;
    try{ var cs=getComputedStyle(el);
      if(cs.display==='none'||cs.visibility==='hidden'
         ||parseFloat(cs.opacity||'1')===0) return false; }catch(e){}
    return true;
  }
  // 入库任务/出库任务页：标题、hash title、正文顶部任一命中
  function taskTitlePage(){
    var names=['入库任务','出库任务'];
    // 1.5.24 放宽：标题/hash/正文顶部含任务名即算（旧版须整行全等，
    // 顶栏带返回箭头/副标题或正文前几行有其它文字时认不出任务页，
    // 填完完整 VIN 停住不自动确认）
    var dt=norm(document.title||'');
    for(var a=0;a<names.length;a++) if(dt.indexOf(names[a])>=0) return true;
    try{ var h=decodeURIComponent(location.hash||'');
      for(var i=0;i<names.length;i++) if(h.indexOf(names[i])>=0) return true;
    }catch(e){}
    var lines=((document.body&&document.body.innerText)||'').split(/\n/)
      .map(function(x){ return norm(x); }).filter(Boolean);
    for(var n=0;n<Math.min(lines.length,12);n++)
      for(var b=0;b<names.length;b++)
        if(lines[n].length<=24&&lines[n].indexOf(names[b])>=0) return true;
    var topLimit=(window.innerHeight||0)*0.25;
    var els=document.querySelectorAll('div,span,p,h1,h2,h3,header,nav,section,a');
    for(var j=0;j<els.length;j++){
      var et=norm(els[j].innerText||els[j].textContent||'');
      if(et.length>24) continue;
      var hit=false;
      for(var c=0;c<names.length;c++) if(et.indexOf(names[c])>=0) hit=true;
      if(!hit) continue;
      if(!rendered(els[j])) continue;
      var r=els[j].getBoundingClientRect();
      if(r.top>=-4&&r.top<=topLimit) return true;
    }
    return false;
  }
  // 结构判定：全页只有一个可见可用输入框（就是本框）、填完整 17 位 VIN、
  // 且无可见提交/保存/确认动作按钮（移车待检等多框/有保存操作页不受影响）
  function singleVinNoAction(){
    if(!isFullVin()) return false;
    var inputs=[];
    document.querySelectorAll('input,textarea').forEach(function(el){
      if((el.type||'').toLowerCase()==='hidden'||el.disabled||el.readOnly) return;
      if(rendered(el)) inputs.push(el);
    });
    if(inputs.length!==1||inputs[0]!==target) return false;
    // 1.5.24：「确认」不再挡 Enter（新确认轮询只点填入后新出现的，
    // 永不点确认入库/提交/保存）；只剩提交/保存挡（操作页防误提交）
    var actions=['提交','保存'], blocked=false;
    document.querySelectorAll('button,a,[role="button"],div,span,uni-button')
      .forEach(function(el){
        if(blocked) return;
        if(actions.indexOf(norm(el.innerText||el.textContent||''))<0) return;
        var r=el.getBoundingClientRect();
        if(r.height>100) return;
        if(rendered(el)) blocked=true;
      });
    return !blocked;
  }
  function enterReason(){
    if(searchLike()) return '搜索框';
    if(!isFullVin()) return '';
    if(taskTitlePage()) return '入库/出库任务页';
    if(singleVinNoAction()) return '单框无动作按钮';
    return '';
  }
  // 发一轮 Enter/confirm：inputmode=none 重新 focus（填值后框已 blur，
  // 不弹输入法），keydown/keypress/keyup 强制 keyCode/which=13
  // （KeyboardEvent 构造器传 keyCode 可能被忽略，uni-app @confirm
  // 若判 keyCode 会收不到），再对输入框及父级派发冒泡 confirm，
  // 最后 blur 并恢复 inputmode。
  function fireEnter(){
    var prevMode=target.getAttribute('inputmode');
    try{ target.setAttribute('inputmode','none'); }catch(e){}
    try{ target.focus({preventScroll:true}); }
    catch(e){ try{ target.focus(); }catch(e2){} }
    ['keydown','keypress','keyup'].forEach(function(type){
      var ev;
      try{ ev=new KeyboardEvent(type,{bubbles:true,cancelable:true,composed:true,
        key:'Enter',code:'Enter',keyCode:13,which:13,
        charCode:(type==='keypress'?13:0)}); }
      catch(e){ ev=document.createEvent('Event'); ev.initEvent(type,true,true); }
      ['keyCode','which'].forEach(function(prop){
        try{ Object.defineProperty(ev,prop,{value:13,configurable:true}); }catch(e){}
      });
      if(type==='keypress'){
        try{ Object.defineProperty(ev,'charCode',{value:13,configurable:true}); }catch(e){}
      }
      target.dispatchEvent(ev);
    });
    var node=target;
    for(var up=0;up<4&&node;up++){
      try{ node.dispatchEvent(new CustomEvent('confirm',
        {bubbles:true,composed:true,detail:{value:v}})); }catch(e){}
      node=node.parentElement;
    }
    try{ target.blur(); }catch(e){}
    try{
      if(prevMode===null) target.removeAttribute('inputmode');
      else target.setAttribute('inputmode',prevMode);
    }catch(e){}
  }
  setTimeout(function(){
    if(whHxInboundConfirmOpen()) return; // 弹窗已开：停链，不搜索不弹提示
    if(location.href!==startHref) return;
    if(((target.value||'')+'').toUpperCase()!==v.toUpperCase()){
      // 1.5.24：填入后网页模型把值回滚/清空时补填一次再确认，
      // 旧版直接放弃整条自动确认链；框里已是另一完整 VIN 则不覆盖
      var cur=((target.value||'')+'').replace(/\s+/g,'');
      if(cur.length>=17) return;
      if(typeof whFillInto==='function') whFillInto(target, v);
      if(((target.value||'')+'').toUpperCase()!==v.toUpperCase()) return;
    }
    var dup=(window.__whHxSearchEl===target&&window.__whHxSearchVin===v
             &&Date.now()-(window.__whHxSearchAt||0)<2500);
    if(!dup){
      var btn=findSearch();
      if(btn){ window.__whHxSearchAt=Date.now(); window.__whHxSearchVin=v; window.__whHxSearchEl=target; tap(btn); }
      else {
        var reason=enterReason();
        if(reason){
          window.__whHxSearchAt=Date.now(); window.__whHxSearchVin=v; window.__whHxSearchEl=target;
          whHxDiag('自动确认：发Enter/confirm（'+reason+'）');
          fireEnter();
        }
      }
    }
    var waited=0;
    var timer=setInterval(function(){
      waited+=100;
      if(whHxInboundConfirmOpen()){ clearInterval(timer); return; }
      if(location.href!==startHref||waited>3000){ clearInterval(timer); return; }
      var now=confirms();
      for(var i=0;i<now.length;i++){
        if(pre.indexOf(now[i])>=0||preSigs.indexOf(sig(now[i]))>=0) continue;
        var node=now[i], related=false, bad=false;
        for(var up=0;up<6&&node;up++){ var t=norm(node.innerText||node.textContent||'');
          if(t.length<=300&&/失败|错误|异常|过期|删除|不存在|无权限/.test(t)){ bad=true; break; }
          if(t.indexOf(v)>=0||(t.length<=300&&(t.indexOf('VIN')>=0||t.indexOf('车架号')>=0))){ related=true; break; }
          node=node.parentElement; }
        if(bad||!related) continue;
        if(window.__whHxConfirmVin===v&&Date.now()-(window.__whHxConfirmAt||0)<2500){ clearInterval(timer); return; }
        window.__whHxConfirmAt=Date.now(); window.__whHxConfirmVin=v;
        tap(now[i]); clearInterval(timer); return;
      }
    },100);
  },150);
}
"""

// 页面判定优先 hash 路由：标题栏读不到（截图标题=读不到），但
// hash=#/pages/inwarehouse/offlinescan?title=%E4%B8%8B... 解码 title 即页名，
// 路径段 offlinescan 等关键词推断其它页；正文/标题只作兜底。
const val JS_ROUTE = """
function whHashPath(){ return ((location.hash||'').split('?')[0]||'').toLowerCase(); }
function whRouteTitle(){
  var m=(location.hash||'').match(/[?&]title=([^&]+)/);
  if(!m) return '';
  try{ return decodeURIComponent(m[1]); }catch(e){ return m[1]; }
}
function whHashPage(){
  var rt=whRouteTitle();
  var known=['下线扫描','入库扫描','下线驳运','入库驳运','无计划移位（驳运）','无计划移位',
             '入库检查','下线管理','入库管理','库内管理'];
  for(var k=0;k<known.length;k++) if(rt===known[k]) return {page:known[k],how:'hash标题'};
  var seg=whHashPath().split('/').filter(Boolean).pop()||'';
  var full=whHashPath();
  function has(){ for(var i=0;i<arguments.length;i++) if(seg.indexOf(arguments[i])>=0) return true; return false; }
  var transfer=has('transfer','carry','dispatch','allocation','transport','boyun');
  if(has('offlinescan','offline-scan')) return {page:'下线扫描',how:'hash'};
  if(has('inboundscan','instockscan','warehousescan','inscan','in-scan')) return {page:'入库扫描',how:'hash'};
  if(has('inboundcheck','instockcheck','warehousecheck','incheck')) return {page:'入库检查',how:'hash'};
  if(has('noplan','unplanned')) return {page:'无计划移位（驳运）',how:'hash'};
  if(transfer && has('offline')) return {page:'下线驳运',how:'hash'};
  if(transfer && has('inbound','instock','inwarehouse','warehouse','stock')) return {page:'入库驳运',how:'hash'};
  if(has('offline')) return {page:'下线管理',how:'hash'};
  if(has('inbound','instock')) return {page:'入库管理',how:'hash'};
  if(full.indexOf('inwarehouse')>=0 && seg && seg!=='index' && seg!=='list') return {page:'入库管理',how:'hash推断'};
  if(has('warehouse','stock','inventory','library')) return {page:'库内管理',how:'hash'};
  if(rt) return {page:rt,how:'hash标题'};
  return {page:'',how:''};
}
function whArrived(name){
  var hp=whHashPage();
  if(hp.page===name) return true;
  if(name==='无计划移位（驳运）' && hp.page==='无计划移位') return true;
  return (typeof whTopTitleIs==='function') && whTopTitleIs(name);
}
// 结果列表签名：编号行/红字结果行（无入库计划、扫描成功、已存在等），
// 确认后列表出现或变化即算确认结束，不等扫描成功文。
function whResultSig(){
  var t=(document.body&&document.body.innerText)||'';
  var lines=t.split(/\r?\n/).map(function(x){return x.trim();}).filter(Boolean);
  var rel=[];
  for(var n=0;n<lines.length;n++){
    var L=lines[n];
    if(/^\d+\s*[:：]/.test(L) || /无入库计划|扫描成功|已存在|未进行|不可入库|不可出库|入库成功|下线成功|驳运成功/.test(L))
      rel.push(L);
  }
  return rel.join('||');
}
"""


// 跳转（移植 iOS quickNavigate viaParent）：先点左上返回退回管理页
// （标题=父项且子项可见才算到管理页），再逐层点击子项并校验标题到达。
// 旧版只 whClickText(父项) 再 whClickText(子项)：在下线扫描页两者都不存在，
// 从未退回管理页，所以永远跳不过去；且点击返回 true 就当到达、立刻填值。
const val JS_GOTO = """
function whNorm(t){ return ((t||'')+'').replace(/[\s\u00a0\u3000]+/g,''); }
function whFindText(text){
  var want=whNorm(text), best=null, bestScore=null;
  var els=document.querySelectorAll('a,button,div,span,li,p,td,section,article,[role="button"]');
  for(var i=0;i<els.length;i++){
    var el=els[i], t=whNorm(el.innerText||el.textContent||'');
    if(!t) continue;
    var exact=(t===want);
    if(!exact && t.indexOf(want)<0) continue;
    if(!exact && t.length>want.length+6) continue;
    if(!whVisible(el)) continue;
    var r=el.getBoundingClientRect();
    var score=[exact?0:1, t.length, r.width*r.height];
    if(!bestScore || score[0]<bestScore[0] ||
       (score[0]===bestScore[0] && (score[1]<bestScore[1] ||
        (score[1]===bestScore[1] && score[2]<bestScore[2])))){ best=el; bestScore=score; }
  }
  return best;
}
function whPageMark(){ try{ return location.href+'|'+whNorm((document.body&&document.body.innerText)||'').slice(0,300); }catch(e){ return ''; } }
function whFire(el,type,x,y){
  var ev=null;
  try{
    if(type.indexOf('pointer')===0 && window.PointerEvent)
      ev=new PointerEvent(type,{bubbles:true,cancelable:true,composed:true,clientX:x,clientY:y,screenX:x,screenY:y,pointerId:1,pointerType:'touch',isPrimary:true,button:0,buttons:1});
    else if(type.indexOf('touch')===0 && window.TouchEvent){
      var touch=null;
      try{ touch=new Touch({identifier:1,target:el,clientX:x,clientY:y,screenX:x,screenY:y,pageX:x,pageY:y}); }catch(e){}
      var touches=touch?[touch]:[];
      ev=new TouchEvent(type,{bubbles:true,cancelable:true,composed:true,
        touches:(type==='touchend'?[]:touches),targetTouches:(type==='touchend'?[]:touches),changedTouches:touches});
    } else if(window.MouseEvent)
      ev=new MouseEvent(type,{bubbles:true,cancelable:true,composed:true,clientX:x,clientY:y,screenX:x,screenY:y,button:0,buttons:1,view:window});
  }catch(e){ ev=null; }
  if(!ev){ ev=document.createEvent('Event'); ev.initEvent(type,true,true); try{ev.clientX=x;ev.clientY=y;}catch(e){} }
  try{ el.dispatchEvent(ev); }catch(e){}
}
function whFireTap(el){
  try{ el.scrollIntoView({block:'center'}); }catch(e){}
  var r=el.getBoundingClientRect(), x=r.left+r.width/2, y=r.top+r.height/2;
  ['pointerdown','mousedown','touchstart','pointerup','mouseup','touchend','click']
    .forEach(function(t){ whFire(el,t,x,y); });
}
function whSleep(ms){ return new Promise(function(r){ setTimeout(r,ms); }); }
// 目标+elementFromPoint+祖先逐层点，每层点完轮询 check，生效即停（防多层重复触发）
async function whTapChain(el, check){
  var chain=[];
  function push(c){ if(c && whVisible(c) && chain.indexOf(c)<0 && c.tagName!=='BODY' && c.tagName!=='HTML') chain.push(c); }
  push(el);
  try{
    el.scrollIntoView({block:'center'});
    var er=el.getBoundingClientRect();
    push(document.elementFromPoint(er.left+er.width/2, er.top+er.height/2));
  }catch(e){}
  var cur=el, levels=0;
  while(cur && levels<4){ push(cur); cur=cur.parentElement; levels++; }
  try{
    var base=el.getBoundingClientRect(), baseArea=Math.max(base.width*base.height,1);
    var anc=el.parentElement, depth=0;
    while(anc && depth<6){
      var ar=anc.getBoundingClientRect();
      if(ar.width*ar.height>=baseArea*6 && ar.width>=120){ push(anc); break; }
      anc=anc.parentElement; depth++;
    }
  }catch(e){}
  chain=chain.slice(0,7);
  for(var i=0;i<chain.length;i++){
    whFireTap(chain[i]);
    if(check()) return true;
    var waited=0;
    while(waited<400){ await whSleep(40); waited+=40; if(check()) return true; }
  }
  return check();
}
function whTopTitleIs(wantText){
  var want=whNorm(wantText);
  var sels=['.van-nav-bar__title','[class*="nav-bar__title"]','[class*="navbar__title"]',
            '[class*="navBar__title"]','[class*="nav-title"]','[class*="page-title"]',
            '[class*="header-title"]','.van-nav-bar .van-ellipsis'];
  for(var si=0;si<sels.length;si++){
    var els=[]; try{ els=document.querySelectorAll(sels[si]); }catch(e){}
    for(var i=0;i<els.length;i++)
      if(whVisible(els[i]) && whNorm(els[i].innerText||els[i].textContent||'')===want) return true;
  }
  var topLimit=(window.innerHeight||0)*0.18;
  var all=document.querySelectorAll('div,span,p,h1,h2,h3,header,nav,section,a');
  for(var j=0;j<all.length;j++){
    if(whNorm(all[j].innerText||all[j].textContent||'')!==want) continue;
    if(!whVisible(all[j])) continue;
    var r=all[j].getBoundingClientRect();
    if(r.top<0||r.top>topLimit) continue;
    if((parseFloat(getComputedStyle(all[j]).fontSize)||0)>=14) return true;
  }
  return false;
}
async function whGoBack(){
  var sels=['.van-nav-bar__left','.van-icon-arrow-left','[class*="nav-bar__left"]',
            '[class*="icon-arrow-left"]','.van-nav-bar .van-icon'];
  for(var s2=0;s2<sels.length;s2++){
    var els=[]; try{ els=document.querySelectorAll(sels[s2]); }catch(e){}
    for(var i=0;i<els.length;i++){
      if(!whVisible(els[i])) continue;
      var before=whPageMark();
      var ok=await whTapChain(els[i], function(){ return whPageMark()!==before; });
      return ok;
    }
  }
  try{
    var beforeH=whPageMark();
    history.back();
    var waited=0;
    while(waited<=1000){ await whSleep(40); waited+=40; if(whPageMark()!==beforeH) return true; }
  }catch(e){}
  return false;
}
async function whWaitChild(child, timeoutMs){
  var waited=0;
  while(waited<=timeoutMs){
    var el=whFindText(child);
    if(el) return el;
    await whSleep(40); waited+=40;
  }
  return null;
}
// viaParent 跳转主流程，结果写 window.__whGotoResult 供原生轮询
async function whGotoViaParent(parent, child){
  window.__whGotoResult='running';
  window.__whGotoLog=['开始 '+parent+'>'+child+' 页='+(whHashPage().page||'?')+' hash='+whHashPath()];
  try{
    var deadline=Date.now()+9000, backs=0, visitedParent=false;
    while(Date.now()<deadline){
      if(!visitedParent){
        if(whArrived(parent) && whFindText(child)){ visitedParent=true; window.__whGotoLog.push('已在'+parent+'(hash)'); }
        else if(whArrived(parent)){
          var w=await whWaitChild(child,1500);
          if(!w){ window.__whGotoLog.push(parent+'里找不到'+child); window.__whGotoResult='child-notfound'; return; }
          visitedParent=true;
        } else if(whFindText(parent) && !whFindVinInput() && !whArrived(child)){
          var pEl=whFindText(parent), bP=whPageMark();
          await whTapChain(pEl, function(){ return whArrived(parent)||whPageMark()!==bP; });
          await whSleep(150); continue;
        } else {
          if(backs>=3){ window.__whGotoLog.push('退3次没到'+parent); window.__whGotoResult='parent-notfound'; return; }
          backs++; window.__whGotoLog.push('退回第'+backs+'次');
          await whGoBack(); window.__whGotoLog.push('退后页='+(whHashPage().page||'?')+' hash='+whHashPath());
          await whSleep(150); continue;
        }
      }
      var childEl=whFindText(child);
      if(childEl){
        var hashBefore=whHashPath();
        var ok=await whTapChain(childEl, function(){ return whArrived(child) || whHashPath()!==hashBefore; });
        if(ok) window.__whGotoLog.push('到达页='+(whHashPage().page||'?')+' hash='+whHashPath());
        // 路由记忆：到达后记住 hash 路由，下次可直达校验
        if(ok){ try{ localStorage.setItem('whRoute:'+child, location.href); }catch(e){} }
        window.__whGotoLog.push('点'+child+(ok?'到达':'没反应'));
        window.__whGotoResult=ok?'ok':'child-no-reaction';
        return;
      }
      await whSleep(100);
    }
    window.__whGotoResult='timeout';
  }catch(e){ window.__whGotoResult='error:'+e; }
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

/** 快捷条切换转场时冻结网页定时器（1.5.10 重写，解决切换卡顿一下）：
 *  旧版 freeze 对全部 WebView 切 LAYER_TYPE_HARDWARE + onPause，unfreeze
 *  再切回 LAYER_TYPE_NONE + onResume：切图层类型会让每个网页层失效、
 *  整屏重新栅格，起止各一次全屏重栅格正落在点击帧与落定帧；且 freeze
 *  在预热绘制之前执行，被 onPause 的目标网页不产生新栅格，预热白等。
 *  现只用 pauseTimers/resumeTimers（全局停/恢复全部 WebView 的布局、
 *  解析与 JS 定时器，转场中页面不再 invalidate 重绘），不触碰图层
 *  类型、不 onPause/onResume，预热好的纹理直接被动画变换，落定也不
 *  重新栅格。Hub 在预热绘制完成后才 freeze、落定一帧后才 unfreeze。
 *  幂等：重复 freeze/unfreeze 是空操作，定时器不叠加暂停/恢复，
 *  回主页等路径无条件调 unfreeze 也不会无谓触碰网页。页面状态/登录
 *  态不变，JS 定时器只是暂停约 0.52 秒后继续。弱引用登记。 */
object WebFreeze {
    private val views: MutableSet<WebView> =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<WebView, Boolean>())
    private var frozen = false
    fun register(wv: WebView) { views.add(wv) }
    fun unregister(wv: WebView) { views.remove(wv) }
    /** 内存警告清理（1.5.12）：清全部 WebView 内存缓存（不清 Cookie/
     *  DOM 存储，登录态不变），给系统让出内存防整进程被杀。 */
    fun clearMemoryCaches() {
        views.toList().forEach { try { it.clearCache(false) } catch (e: Exception) { } }
    }
    fun freeze() {
        if (frozen) return
        frozen = true
        try { views.firstOrNull()?.pauseTimers() } catch (e: Exception) { }
    }
    fun unfreeze() {
        if (!frozen) return
        frozen = false
        try { views.firstOrNull()?.resumeTimers() } catch (e: Exception) { }
    }
}

/** 模块被释放时（内存警告清理停靠模块/退出）彻底销毁 WebView（1.5.12）：
 *  旧版从不 destroy，释放组合后原生 WebView 内存不回收。正常常驻期间
 *  不触发，页面/登录态不变；释放后下次进入新建并自动登录。 */
@Composable
fun DisposeWebViewOnRelease(webView: WebView) {
    DisposableEffect(webView) {
        onDispose {
            WebFreeze.unregister(webView)
            try {
                webView.stopLoading()
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.removeAllViews()
                webView.destroy()
            } catch (e: Exception) { }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
fun makeWebView(context: Context, desktopUa: Boolean = false): WebView {
    val wv = WebView(context)
    // 首帧白底（1.5.9）：网页没画出来前 WebView 硬件层可能先出一帧黑，
    // 首次打开软件时展开层里就是一整块黑影；垫白底与页面/模块白底一致
    wv.setBackgroundColor(android.graphics.Color.WHITE)
    WebFreeze.register(wv)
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
fun VwmsModule(active: Boolean, diagEnabled: Boolean, scanSignal: Boolean, onScanHandled: () -> Unit) {
    val context = LocalContext.current
    var scanning by remember { mutableStateOf(false) }
    var showShortcuts by remember { mutableStateOf(false) }
    var showRecords by remember { mutableStateOf(false) }
    // 正常扫码查库显示（1.5.21）：识别后查本地记录，有才显示之前数据，
    // 非阻塞卡片，不拦截/延迟填入确认；无记录不显示（并清掉旧卡片）。
    var scanNotice by remember { mutableStateOf<Pair<WarehouseLookup, Long>?>(null) }
    // 只有手动打开扫描（右侧扫码按钮）才查库比对；业务点框扫描不比对（Ws 修正）
    var manualScanLookup by remember { mutableStateOf(false) }
    val pendingChainRef = remember { arrayOfNulls<String>(1) } // 入库驳运/下线驳运（普通引用，避免状态捕获竞态）
    val lastScanRef = remember { arrayOf("", 0L) } // 同VIN防扫码回调双触发（新token会绕过JS阶段锁）
    var lastVin6 by remember { mutableStateOf("") }
    var diagText by remember { mutableStateOf("上汽检测：等待点框/扫码") }
    val vinBlockedRef = remember { arrayOfNulls<String>(1) } // mismatch/unverified：不进驳运链
    var chainToken by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val webView = remember { makeWebView(context) }
    DisposeWebViewOnRelease(webView)
    // 桥接/页面回调只建一次，闭包里读 diagEnabled 会拿到首次组合的旧值；
    // 用 updatedState 读当前值。检测关闭时不再写 diagText 状态（1.5.10：
    // 旧版每次点框判定都写状态触发整模块重组，哪怕检测条根本没显示）。
    val diagEnabledState = rememberUpdatedState(diagEnabled)

    fun eval(js: String) { webView.post { webView.evaluateJavascript(js, null) } }
    fun fillAndConfirm(fullVin: String, token: Int = 0, stage: String = "scan") {
        val vin6 = fullVin.takeLast(6)
        val full = if (fullVin.length == 17) fullVin.uppercase() else ""
        // 同步 iOS 1.7.20-1.7.23：阶段隔离（扫描页选择/确认、无计划选择或确认一次后停、
        // 查询/检查只确认、驳运页选择→开始驳运）；只点填入后新出现按钮；
        // 弹窗/卡片完整 VIN 与扫描完整 VIN 全等才点，不相同/无完整 VIN 停住提示，
        // 不能只比后6位；不点提交/保存。
        eval("""(function(){ $JS_FILL_INTO $JS_ROUTE
          var stageKey='$token-$stage-$vin6';
          window.__whStages=window.__whStages||{};
          if(window.__whStages[stageKey]) return; window.__whStages[stageKey]=true;
          window.__whStage=stageKey;
          var page=whHashPage().page||'';
          var isNoPlan=page.indexOf('无计划')>=0;
          var isQuery=/查询|检查/.test(page);
          var isTransfer=('$stage'==='transfer'||/驳运/.test(page))&&!isNoPlan;
          if('$stage'==='scan'){ window.__whResultBase=whResultSig(); window.__whHashBase=whHashPath(); }
          var startHref=location.href;
          function normT(t){ return ((t||'')+'').replace(/\s+/g,''); }
          function named(name){ var out=[];
            document.querySelectorAll('button,div,span,a').forEach(function(b){
              if(normT(b.innerText||b.textContent||'')===name){ var r=b.getBoundingClientRect();
                if(r.width>0&&r.height>0) out.push(b); }});
            return out; }
          function sig(el){ var r=el.getBoundingClientRect();
            return Math.round(r.left/4)+','+Math.round(r.top/4)+','+Math.round(r.width/4)+','+Math.round(r.height/4); }
          var autoNames=isNoPlan?['确认','选择']:(isTransfer?['确认','选择','开始驳运']:(isQuery?['确认']:['确认','选择']));
          var pre=[], preSigs=[];
          autoNames.forEach(function(n){ named(n).forEach(function(el){ pre.push(el); preSigs.push(sig(el)); }); });
          var vinBlocked='';
          function vinVerdict(el){
            if(!'$full') return 'unverified';
            var node=el;
            for(var up=0;up<8&&node;up++){
              var t=normT(node.innerText||node.textContent||'').toUpperCase();
              if(t.length<=300&&/失败|错误|异常|过期|删除|不存在|无权限/.test(t)) return 'unverified';
              var found=[], re=/[A-HJ-NPR-Z0-9]{17}/g, m;
              while((m=re.exec(t))!==null){
                var before=m.index>0?t.charAt(m.index-1):'', after=t.charAt(m.index+17);
                if(/[A-Z0-9]/.test(before)||/[A-Z0-9]/.test(after)) continue;
                found.push(m[0]);
              }
              if(found.length) return found.indexOf('$full')>=0?'match':'mismatch';
              if(t.length>500) break;
              node=node.parentElement;
            }
            return 'unverified';
          }
          var fillTries=0, filledOk=false;
          function doFill(){
            var el=whFindVinInput();
            if(!el) return false;
            if(el.value!=='$vin6') whFillInto(el, '$vin6', true);
            return el.value==='$vin6';
          }
          filledOk=doFill();
          var clicked={}, waited=0, lastAct=0, reported=false;
          function reportBlocked(){
            if(reported||!vinBlocked) return; reported=true;
            try{ WhBridge.event(vinBlocked==='mismatch'?'vinmismatch':'vinunverified'); }catch(e){}
          }
          var timer=setInterval(function(){
            if(window.__whStage!==stageKey){ clearInterval(timer); return; }
            if(location.href!==startHref){ clearInterval(timer); return; }
            waited+=100; var acted=false;
            if(!filledOk){
              if(fillTries<2&&waited%600<100){ fillTries++; filledOk=doFill(); }
              if(!filledOk&&waited<5000) return;
            }
            if(isTransfer&&!filledOk) return;
            function tryClick(name){
              if(clicked[name]) return false;
              var best=null,bestArea=0;
              named(name).forEach(function(b){
                if(pre.indexOf(b)>=0||preSigs.indexOf(sig(b))>=0) return;
                var verdict=vinVerdict(b);
                if(verdict!=='match'){
                  if(verdict==='mismatch') vinBlocked='mismatch';
                  else if(!vinBlocked) vinBlocked='unverified';
                  return;
                }
                var r=b.getBoundingClientRect(), area=r.width*r.height;
                if(!best||area<bestArea){ best=b; bestArea=area; }
              });
              if(!best) return false;
              var r=best.getBoundingClientRect(), x=r.left+r.width/2, y=r.top+r.height/2;
              ['pointerdown','pointerup','click'].forEach(function(type){
                var ev; try{ ev=new PointerEvent(type,{bubbles:true,cancelable:true,clientX:x,clientY:y,pointerId:1}); }
                catch(e){ ev=new MouseEvent(type,{bubbles:true,cancelable:true,clientX:x,clientY:y}); }
                best.dispatchEvent(ev);});
              clicked[name]=true; return true;
            }
            var resChanged=('$stage'==='scan'&&window.__whResultBase!==undefined
              &&whResultSig()!==window.__whResultBase
              &&whResultSig().toUpperCase().indexOf('$vin6')>=0);
            if(resChanged&&!clicked['选择']){ clearInterval(timer); return; }
            vinBlocked='';
            if(!isQuery&&!clicked['选择']&&tryClick('选择')){
              acted=true;
              if(isNoPlan){ clearInterval(timer); return; }
            }
            if(isTransfer&&!acted&&vinBlocked!=='mismatch'&&(clicked['选择']||waited>900)
               &&document.body.innerText.indexOf('结束驳运')<0&&tryClick('开始驳运')) acted=true;
            if(!acted&&vinBlocked!=='mismatch'&&!clicked['确认']&&!clicked['选择']&&tryClick('确认')){
              acted=true;
              if(isNoPlan){ clearInterval(timer); return; }
            }
            if(clicked['开始驳运']){ clearInterval(timer); return; }
            if(!clicked['选择']&&!clicked['确认']&&vinBlocked==='mismatch'&&waited>900){
              reportBlocked(); clearInterval(timer); return;
            }
            if(acted) lastAct=waited;
            if(waited>6000||(waited-lastAct>1200&&(clicked['确认']||clicked['选择']))
               ||(!clicked['确认']&&!clicked['选择']&&waited>3000)){
              if(!clicked['选择']&&!clicked['确认']) reportBlocked();
              clearInterval(timer);
            }
          },100);
        })();""")
    }
    fun gotoShortcut(parent: String, child: String, token: Int = -1, after: (() -> Unit)? = null) {
        // 移植 iOS viaParent：JS 内退回管理页→点子项→校验标题到达，
        // 原生只轮询结果；到达才回调填值，失败 toast 不再假装成功。
        scope.launch {
            eval("(function(){ $JS_FILL_INTO $JS_ROUTE $JS_GOTO whGotoViaParent('$parent','$child'); })();")
            var result = ""
            repeat(60) {
                if (token >= 0 && token != chainToken) return@launch
                delay(250)
                webView.evaluateJavascript("window.__whGotoResult||''") { r ->
                    result = r?.trim('"') ?: ""
                }
                delay(60)
                if (result == "ok") { after?.invoke(); return@launch }
                if (result.isNotEmpty() && result != "running") {
                    Toast.makeText(context, "打开$child 失败($result)，请手动点", Toast.LENGTH_SHORT).show()
                    return@launch
                }
            }
            Toast.makeText(context, "打开$child 超时，请手动点", Toast.LENGTH_SHORT).show()
        }
    }

    // 上汽扫码原流程（1.5.21 恢复）：扫码后直接填后 6 位走原自动链，
    // 不再查重弹框拦截。page 为扫码时所在页面名（记入扫码记录）。
    val proceedVwmsScan = proceed@{ vin: String, page: String ->
        // 扫码入口守卫（1.5.18）：非 17 位校验正确 VIN 不填入
        if (Vin.incompleteReason(vin) != null) return@proceed
        scanning = false
        val nowMs = System.currentTimeMillis()
        if (vin == lastScanRef[0] && nowMs - (lastScanRef[1] as Long) < 3000) return@proceed
        lastScanRef[0] = vin; lastScanRef[1] = nowMs
        chainToken++
        vinBlockedRef[0] = null
        val myToken = chainToken
        val myVin6 = vin.takeLast(6)
        lastVin6 = myVin6
        saveWarehouseRecord(context, "上汽仓储", vin, page)
        // 当前在入库扫描/下线扫描页则成功后进对应驳运（轮询成功提示含后6位）
        eval("""(function(){ $JS_FILL_INTO $JS_ROUTE var t=document.body.innerText||'';
          var lines=t.split(/\r?\n/).map(function(x){return x.trim();}).filter(Boolean);
          var rel=[]; for(var n=0;n<lines.length;n++) if(lines[n].indexOf('扫描成功')>=0) rel.push(lines.slice(n,n+8).join('|'));
          window.__whSig=rel.join('||');
          document.querySelectorAll('div,span,p,li,td,section').forEach(function(el){
            var et=(el.innerText||'').replace(/\s+/g,'');
            if(et.indexOf('扫描成功')<0||et.length>240) return;
            var childHas=false;
            for(var ch=0;ch<el.children.length;ch++) if(((el.children[ch].innerText||'').replace(/\s+/g,'')).indexOf('扫描成功')>=0) childHas=true;
            if(!childHas) el.setAttribute('data-wh-old','1');});
          var hp=whHashPage().page;
          WhBridge.event(hp==='下线扫描'?'offline':(hp==='入库扫描'?'inbound':
            (t.indexOf('下线扫描')>=0?'offline':(t.indexOf('入库扫描')>=0?'inbound':'other'))));
        })();""")
        Toast.makeText(context, "识别成功 "+myVin6, Toast.LENGTH_SHORT).show()
        fillAndConfirm(vin, myToken, "scan")
        scope.launch {
            // 轮询成功提示最多 12 秒，成功后退管理再进驳运自动填
            val pollStart = System.currentTimeMillis()
            var done = false
            repeat(20) {
                if (!done) {
                    delay(500)
                    var success = false
                    // 成功三路（对齐 iOS）：签名变化含本次VIN6 / 出现未标记新成功元素 /
                    // 同签名含VIN6且已等≥4秒（同车重扫页面不重渲染兜底）
                    webView.evaluateJavascript(
                        "(function(){ $JS_FILL_INTO $JS_ROUTE var res=whResultSig(); var resChanged=window.__whResultBase!==undefined && res!==window.__whResultBase && res.toUpperCase().indexOf('$myVin6')>=0; var t=document.body.innerText||''; var succ=t.indexOf('扫描成功')>=0 && t.toUpperCase().indexOf('$myVin6')>=0; return resChanged || succ; })();"
                    ) { r -> success = r == "true" }
                    delay(200)
                    if (success && pendingChainRef[0] != null && myToken == chainToken && vinBlockedRef[0] == null) {
                        done = true
                        val parent = if (pendingChainRef[0] == "下线驳运") "下线管理" else "入库管理"
                        val child = pendingChainRef[0]!!
                        pendingChainRef[0] = null
                        gotoShortcut(parent, child, myToken) { if (myToken == chainToken && vinBlockedRef[0] == null) fillAndConfirm(vin, myToken, "transfer") }
                    }
                }
            }
            // 无成功不强制跳转（对齐iOS）
        }
    }

    LaunchedEffect(Unit) {
        webView.addJavascriptInterface(WhBridge(context, "vwms",
            onScan = { manualScanLookup = false; scanning = true
                if (diagEnabledState.value) diagText = "上汽检测：已收到扫码请求，打开扫码页" },
            onEvent = { name ->
                when {
                    name.startsWith("diag:") ->
                        if (diagEnabledState.value) diagText = "上汽检测：" + name.removePrefix("diag:")
                    name == "vinmismatch" -> {
                        vinBlockedRef[0] = name; pendingChainRef[0] = null
                        Toast.makeText(context, "车架号不一致，未自动确认，请核对", Toast.LENGTH_LONG).show()
                    }
                    name == "vinunverified" -> {
                        vinBlockedRef[0] = name; pendingChainRef[0] = null
                        Toast.makeText(context, "未比对到完整车架号，未自动确认，请核对", Toast.LENGTH_LONG).show()
                    }
                    name == "endfail" -> Toast.makeText(context,
                        "结束驳运未成功，未返回下线管理", Toast.LENGTH_SHORT).show()
                    name == "endtimeout" -> Toast.makeText(context,
                        "结束驳运结果未确认，未返回下线管理", Toast.LENGTH_SHORT).show()
                    else -> pendingChainRef[0] = when (name) {
                        "offline" -> "下线驳运"; "inbound" -> "入库驳运"; else -> null }
                }
            }), "WhBridge")
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                CookieManager.getInstance().flush()
                val cred = CredentialVault.load(context, "vwms")
                view.evaluateJavascript(JS_HIDE_TOAST + JS_FILL_INTO + JS_ROUTE + JS_GOTO + "window.__whDiagEnabled=${diagEnabledState.value};" + jsLogin("vwms", cred) + VWMS_TAP_JS, null)
            }
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val scheme = req.url.scheme ?: ""
                return scheme !in listOf("http", "https")
            }
        }
        webView.loadUrl("https://vwms-pv.saicmotor.com/mobile/")
    }
    LaunchedEffect(scanSignal) { if (scanSignal) { manualScanLookup = true; scanning = true; onScanHandled() } }
    LaunchedEffect(diagEnabled) { eval("window.__whDiagEnabled=$diagEnabled;") }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
        if (diagEnabled) DiagStrip(diagText)
        // 顶部工具条：快捷 / 记录 / 刷新
        Row(Modifier.align(Alignment.TopEnd).zIndex(3f).padding(top = 28.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ToolChip("快捷") { showShortcuts = true }
            ToolChip("记录") { showRecords = true }
            ToolChip("刷新") { webView.reload() }
        }
        if (scanning) {
            NativeScanOverlay(onCancel = { scanning = false; manualScanLookup = false }) { vin ->
                // 扫码入口守卫（1.5.18）：非 17 位校验正确 VIN 不填入
                if (Vin.incompleteReason(vin) != null) return@NativeScanOverlay
                scanning = false
                // 1.5.21：打开扫描识别后查本地记录库（保存本次之前查，
                // 显示的是之前数据）；有相同 VIN 非阻塞显示，没有不显示。
                // 不弹框拦截、不只查不填，填入确认流程照常立即走。
                scanNotice = if (!manualScanLookup) null else {
                    val previous = findWarehouseRecordsByVin(context, vin)
                    if (previous.isEmpty()) null
                    else WarehouseLookup(vin, previous) to System.currentTimeMillis()
                }
                manualScanLookup = false
                captureWarehousePage(webView, VWMS_KNOWN_PAGES) { page ->
                    proceedVwmsScan(vin, page)
                }
            }
        }
        scanNotice?.let { (lookup, shownAt) ->
            PreviousScanCard(lookup, shownAt) { scanNotice = null }
        }
    }
    if (showRecords) WarehouseRecordsSheet { showRecords = false }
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
                            if (child == "入库扫描") pendingChainRef[0] = "入库驳运"
                            if (child == "下线扫描") pendingChainRef[0] = "下线驳运"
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
    // 下线驳运手动结束成功自动退回下线管理（1.5.15 同步 iOS 1.7.45，
    // 只改上汽下线驳运）：结束仍手动点不自动点、不拦截；成功提示新出现/
    // 页面离开下线驳运/结束按钮持续消失才返回；确认框等手动确认（取消停），
    // 失败提示/超时不返回。其它驳运不扩大。
    (function(){
      var node=el, isEnd=false;
      for(var d=0;d<5&&node;d++){
        if(((node.innerText||node.textContent||'')+'').replace(/\s+/g,'')==='结束驳运'){ isEnd=true; break; }
        node=node.parentElement;
      }
      if(!isEnd) return;
      var page=(typeof whHashPage==='function')?whHashPage().page:'';
      var bodyT=(document.body&&document.body.innerText)||'';
      if(page!=='下线驳运' && bodyT.indexOf('下线驳运')<0) return;
      if(window.__whEndWatch) return; window.__whEndWatch=true;
      function txt(){ return (document.body&&document.body.innerText)||''; }
      function hasBtn(name){
        var out=false;
        document.querySelectorAll('button,div,span,a').forEach(function(b){
          if(out) return;
          if(((b.innerText||b.textContent||'')+'').replace(/\s+/g,'')!==name) return;
          var r=b.getBoundingClientRect(); if(r.width>0&&r.height>0) out=true;
        });
        return out;
      }
      function succSig(){ var m=txt().match(/驳运成功|结束成功|操作成功|提交成功/g); return m?m.length:0; }
      function failSig(){ var m=txt().match(/驳运失败|结束失败|操作失败|提交失败/g); return m?m.length:0; }
      var baseSucc=succSig(), baseFail=failSig(), startHref=location.href;
      var waited=0, gonePolls=0, sawConfirm=false, deadline=30000;
      var timer=setInterval(function(){
        waited+=400;
        function stop(){ clearInterval(timer); window.__whEndWatch=false; }
        if(failSig()>baseFail){ stop();
          try{ WhBridge.event('endfail'); }catch(e2){} return; }
        var confirmOpen=hasBtn('确认')&&hasBtn('取消');
        if(confirmOpen){ sawConfirm=true; deadline=waited+30000; gonePolls=0; return; }
        if(sawConfirm && hasBtn('结束驳运')){ stop(); return; } // 取消确认
        var nowPage=(typeof whHashPage==='function')?whHashPage().page:'';
        var leftPage=(nowPage && nowPage!=='下线驳运') || location.href!==startHref;
        if(!hasBtn('结束驳运') && txt().indexOf('加载')<0) gonePolls++; else gonePolls=0;
        if(succSig()>baseSucc || leftPage || (waited>=1600 && gonePolls>=3)){
          stop();
          (async function(){
            for(var i=0;i<3;i++){
              if(typeof whArrived==='function' && whArrived('下线管理')) return;
              if(typeof whGoBack==='function') await whGoBack();
              await new Promise(function(r){ setTimeout(r,350); });
            }
          })();
          return;
        }
        if(waited>deadline){ stop();
          try{ WhBridge.event('endtimeout'); }catch(e2){} }
      },400);
    })();
    if(!whIsVinInput(el)){
      if(window.__whDiagEnabled){ try{ WhBridge.event('diag:点框判定：没认出 VIN 框'); }catch(e2){} }
      return;
    }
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
fun HongXunModule(active: Boolean, diagEnabled: Boolean, scanSignal: Boolean, onScanHandled: () -> Unit) {
    val context = LocalContext.current
    var scanning by remember { mutableStateOf(false) }
    var showRecords by remember { mutableStateOf(false) }
    // 正常扫码查库显示（1.5.21）：识别后查本地记录，有才显示之前数据，
    // 非阻塞卡片，不拦截/延迟填入确认；无记录不显示（并清掉旧卡片）。
    var scanNotice by remember { mutableStateOf<Pair<WarehouseLookup, Long>?>(null) }
    // 只有手动打开扫描（右侧扫码按钮）才查库比对；业务点框扫描不比对（Ws 修正）
    var manualScanLookup by remember { mutableStateOf(false) }
    var diagText by remember { mutableStateOf("鸿讯检测：等待点框/扫码") }
    val webView = remember { makeWebView(context) }
    DisposeWebViewOnRelease(webView)
    val diagEnabledState = rememberUpdatedState(diagEnabled) // 同上汽：桥接闭包读当前值，关闭时不写状态重组
    fun eval(js: String) { webView.post { webView.evaluateJavascript(js, null) } }

    // 鸿讯扫码原流程（1.5.21 恢复）：扫码后直接填完整 VIN 走原自动链，
    // 不再查重弹框拦截。page 为扫码时所在页面名（记入扫码记录）。
    fun proceedHongXunScan(vin: String, page: String) {
        saveWarehouseRecord(context, "鸿讯物流", vin, page)
        eval("""(function(){ $JS_FILL_INTO $JS_HX_AUTO
          window.__whLastVin='$vin'; window.__whLastVinAt=Date.now();
          if(whHxInboundConfirmOpen()){ try{ WhBridge.event('hxconfirmopen'); }catch(e){} return; }
          var el=whFindVinInput();
          // 扫码回填守卫（1.5.14）：只填真 VIN 框，实际库位等库位框不误填
          if(el && !whHxExcludedTap(el,
              (el.getBoundingClientRect().top+el.getBoundingClientRect().bottom)/2)){
            whFillInto(el, '$vin'); whHxAfterFill(el, '$vin'); }
        })();""")
    }

    LaunchedEffect(Unit) {
        webView.addJavascriptInterface(WhBridge(context, "hongxun",
            onScan = { manualScanLookup = false; scanning = true
                if (diagEnabledState.value) diagText = "鸿讯检测：已收到扫码请求，打开扫码页" },
            onEvent = { name ->
                if (name.startsWith("diag:") && diagEnabledState.value)
                    diagText = "鸿讯检测：" + name.removePrefix("diag:")
                if(name == "hxconfirmopen")
                    Toast.makeText(context, "入库确认弹窗内不自动填入，请选库位后手动确认入库",
                        Toast.LENGTH_SHORT).show()
            }), "WhBridge")
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                CookieManager.getInstance().flush()
                val cred = CredentialVault.load(context, "hongxun")
                view.evaluateJavascript(JS_HIDE_TOAST + JS_FILL_INTO + JS_HX_AUTO + "window.__whDiagEnabled=${diagEnabledState.value};" + jsLogin("hongxun", cred) + HONGXUN_TAP_JS, null)
            }
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val scheme = req.url.scheme ?: ""
                return scheme !in listOf("http", "https")
            }
        }
        webView.loadUrl("https://www.hongxunyun.cn/wms-app/pages/login/index?redirect=%252Fpages%252Fhome%252Findex")
    }
    LaunchedEffect(scanSignal) { if (scanSignal) { manualScanLookup = true; scanning = true; onScanHandled() } }
    LaunchedEffect(diagEnabled) { eval("window.__whDiagEnabled=$diagEnabled;") }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
        if (diagEnabled) DiagStrip(diagText)
        // 扫码记录入口（1.5.19 同步 iOS 1.7.50）：只加记录小钮，少挡网页按钮
        Row(Modifier.align(Alignment.TopEnd).zIndex(3f).padding(top = 28.dp, end = 8.dp)) {
            ToolChip("记录") { showRecords = true }
        }
        if (scanning) {
            NativeScanOverlay(onCancel = { scanning = false; manualScanLookup = false }) { vin ->
                // 扫码入口守卫（1.5.18）：非 17 位校验正确 VIN 不填入
                if (Vin.incompleteReason(vin) != null) return@NativeScanOverlay
                scanning = false
                // 1.5.21：打开扫描识别后查本地记录库（保存本次之前查，
                // 显示的是之前数据）；有相同 VIN 非阻塞显示，没有不显示。
                // 不弹框拦截、不只查不填，填入确认流程照常立即走。
                scanNotice = if (!manualScanLookup) null else {
                    val previous = findWarehouseRecordsByVin(context, vin)
                    if (previous.isEmpty()) null
                    else WarehouseLookup(vin, previous) to System.currentTimeMillis()
                }
                manualScanLookup = false
                captureWarehousePage(webView, HONGXUN_KNOWN_PAGES) { page ->
                    proceedHongXunScan(vin, page)
                }
            }
        }
        scanNotice?.let { (lookup, shownAt) ->
            PreviousScanCard(lookup, shownAt) { scanNotice = null }
        }
    }
    if (showRecords) WarehouseRecordsSheet { showRecords = false }
}

// 鸿讯（对齐 iOS 1.6.4–1.6.6）：只有 VIN 框右侧红框区（右 28%）点按开扫码；
// 左侧点进 VIN 输入框才自动填上次完整 VIN（无上次则取页面上方 17 位，移车待检）；
// 实际库位/目的库区/库道/库位/请选择/电检库位及弹窗内库位下拉不激活不填
// （1.5.14 鸿讯专属 whHxExcludedTap，点按透传原生下拉；任意输入框右半扫描
// 是 iOS 专属，安卓不新增）；同一 VIN 3 秒内只自动填一次；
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
  // 手动输入/粘贴完整 VIN 后自动确认（1.5.24 补）：旧版只有扫码填入
  // 与左侧点填走 whHxAfterFill，手输满 17 位没有任何触发。只认真实
  // 输入事件（程序填入的合成 input 不触发，不与扫码/左点重复），
  // 真 VIN 框、非登录页、非库位框，停输 600ms 后走原自动链一次
  // （搜索/Enter/新确认，去重与入库确认弹窗守卫都在 whHxAfterFill）。
  var manualTimer=0;
  document.addEventListener('input', function(e){
    if(!e || !e.isTrusted) return;
    var el=e.target;
    if(!el || !whIsVinInput(el)) return;
    if(document.querySelector('input[type=password]')) return;
    var val=((el.value||'')+'').replace(/\s+/g,'').toUpperCase();
    if(!/^[A-HJ-NPR-Z0-9]{17}$/.test(val)) return;
    var r=el.getBoundingClientRect();
    if(whHxExcludedTap(el, (r.top+r.bottom)/2)) return;
    clearTimeout(manualTimer);
    manualTimer=setTimeout(function(){
      if(((el.value||'')+'').replace(/\s+/g,'').toUpperCase()!==val) return;
      if(typeof whHxAfterFill==='function') whHxAfterFill(el, val);
    }, 600);
  }, true);
  document.addEventListener('touchend', function(e){
    if(e && !e.isTrusted) return;
    if(Date.now()-touchStartAt>600) return;
    var touch=e.changedTouches && e.changedTouches[0];
    if(!touch) return;
    var cx=touch.clientX, cy=touch.clientY;
    var el=document.elementFromPoint(cx, cy) || e.target;
    if(typeof whHxInboundConfirmOpen==='function' && whHxInboundConfirmOpen()) return;
    // 登录框不扫不填（同步 iOS 1.7.18）
    var pw=document.querySelector('input[type=password]');
    if(pw){ var pr=pw.getBoundingClientRect(); if(pr.width>0&&pr.height>0) return; }
    if(el && el.getAttribute && /username|current-password|new-password|one-time-code/
        .test((el.getAttribute('autocomplete')||'').toLowerCase())) return;
    // 库位框排除（1.5.14）：实际库位等下拉/弹窗库位框点按透传原生下拉，
    // 不开扫码、不自动填、不弹键盘；真点中 VIN 框（或其占位包裹层）不排除，
    // 鸿讯 VIN 框右 28% 扫码/左侧填入照常。包裹层须真含该 VIN 输入框且
    // 自身文不含库位类标签，防弹窗大容器把库位下拉误认成 VIN 点按。
    var tappedVin0=tappedVinInput(el);
    var vinTap=!!(tappedVin0 && el && el.contains && el.contains(tappedVin0)
      && el.getBoundingClientRect && el.getBoundingClientRect().height<=90
      && !/(实际库位|目的库|电检库位|库区|库道|库位)/
           .test(((el.innerText||el.textContent||'')+'').replace(/\s+/g,'')));
    if(!vinTap && whHxExcludedTap(el, cy)){
      whHxDiag('库位框：不扫不填，透传原生下拉'); return; }
    var bandInput=vinInputInBand(cy);
    var scanRow=labelBand('扫VIN码', cy);
    var redBox=cx >= window.innerWidth * 0.72;
    if(!bandInput && !scanRow && !(redBox && placeholderInBand(cy))){
      whHxDiag('点框判定：没认出 VIN 框'); return;
    }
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
    if(whHxExcludedTap(target, cy)) return;
    var pm=((document.body.innerText||'')+'').match(/[A-HJ-NPR-Z0-9]{17}/g) || [];
    var uniq=[...new Set(pm)];
    var lastFresh=(window.__whLastVin && Date.now()-(window.__whLastVinAt||0)<600000)
      ? window.__whLastVin : '';
    var fillVin=uniq.length===1 ? uniq[0] : lastFresh;
    if(!fillVin) return;
    e.preventDefault(); e.stopPropagation();
    if(fillVin===lastAutoFillVin && Date.now()-lastAutoFillAt<3000) return;
    lastAutoFillVin=fillVin; lastAutoFillAt=Date.now();
    whFillInto(target, fillVin);
    whHxAfterFill(target, fillVin);
  }, true);
})();
"""

/** 预调表扫码搜索共用 JS 小工具（1.5.22 同步 iOS）：同源 iframe 一并找，
 *  描述只回标签/类名/尺寸等结构信息，不回页面文字内容。 */
private const val YDB_JS_COMMON = """
function ydbDocs(){
  var out=[document];
  function walk(win, depth){
    if(depth>2) return;
    try{
      var frs=win.frames;
      for(var i=0;i<frs.length;i++){
        try{
          var d=frs[i].document;
          if(d && out.indexOf(d)<0){ out.push(d); walk(frs[i], depth+1); }
        }catch(e){}
      }
    }catch(e){}
  }
  walk(window, 0);
  return out;
}
function ydbVisible(el){
  try{
    if(!el || !el.getBoundingClientRect) return false;
    var r=el.getBoundingClientRect();
    if(r.width<=0 || r.height<=0) return false;
    var st=el.ownerDocument.defaultView.getComputedStyle(el);
    return st.display!=='none' && st.visibility!=='hidden';
  }catch(e){ return false; }
}
function ydbDesc(el){
  try{
    if(!el) return 'none';
    var c='';
    try{ c=(el.className && el.className.baseVal!==undefined)
      ? el.className.baseVal : (el.className||''); }catch(e){}
    var r=el.getBoundingClientRect();
    return (el.tagName||'?').toLowerCase()
      + (el.id ? '#'+String(el.id).substring(0,24) : '')
      + (c ? '.'+String(c).split(' ').join('.').substring(0,40) : '')
      + ' ' + Math.round(r.width) + 'x' + Math.round(r.height)
      + '@' + Math.round(r.left) + ',' + Math.round(r.top);
  }catch(e){ return '?'; }
}
function ydbHint(el){
  var t='';
  try{
    ['placeholder','aria-label','title','name','id','data-placeholder'].forEach(function(a){
      t+=' '+((el.getAttribute && el.getAttribute(a))||'');
    });
    t+=' '+((el.className && el.className.baseVal!==undefined)
      ? el.className.baseVal : (el.className||''));
  }catch(e){}
  return t.toLowerCase();
}
function ydbFill(el, v){
  try{ el.focus({preventScroll:true}); }catch(e){ try{ el.focus(); }catch(e2){} }
  var tag=(el.tagName||'').toUpperCase();
  if(tag==='INPUT' || tag==='TEXTAREA'){
    try{
      var proto=tag==='TEXTAREA'
        ? el.ownerDocument.defaultView.HTMLTextAreaElement.prototype
        : el.ownerDocument.defaultView.HTMLInputElement.prototype;
      var setter=Object.getOwnPropertyDescriptor(proto,'value').set;
      setter.call(el, v);
    }catch(e){ el.value=v; }
    try{ el.dispatchEvent(new InputEvent('input',
      {bubbles:true, inputType:'insertText', data:v})); }
    catch(e){ el.dispatchEvent(new Event('input',{bubbles:true})); }
    el.dispatchEvent(new Event('change',{bubbles:true}));
  }else if(el.isContentEditable){
    try{
      var sel=el.ownerDocument.defaultView.getSelection();
      var range=el.ownerDocument.createRange();
      range.selectNodeContents(el);
      sel.removeAllRanges(); sel.addRange(range);
      el.ownerDocument.execCommand('insertText', false, v);
    }catch(e){ el.textContent=v; }
  }
}
function ydbEnter(el){
  ['keydown','keypress','keyup'].forEach(function(type){
    try{
      var ev=new KeyboardEvent(type,{key:'Enter', code:'Enter',
        keyCode:13, which:13, bubbles:true, cancelable:true});
      try{ Object.defineProperty(ev,'keyCode',{get:function(){return 13;}}); }catch(e){}
      try{ Object.defineProperty(ev,'which',{get:function(){return 13;}}); }catch(e){}
      el.dispatchEvent(ev);
    }catch(e){}
  });
}
function ydbInputs(){
  var out=[];
  ydbDocs().forEach(function(doc){
    try{
      var els=doc.querySelectorAll('input, textarea, [contenteditable="true"]');
      for(var i=0;i<els.length;i++) out.push(els[i]);
    }catch(e){}
  });
  return out;
}
function ydbInputValue(el){
  var tag=(el.tagName||'').toUpperCase();
  if(tag==='INPUT' || tag==='TEXTAREA') return el.value||'';
  return el.textContent||'';
}
"""

/** ① DOM 文本查找：文本节点含完整 VIN 的最小可见元素滚动到中间并高亮。
 *  腾讯文档表格多为 canvas 渲染时这里找不到，交给 ②③ 兜底。 */
private fun ydbDomFindJs(vin: String): String = """
(function(){
  try{
  $YDB_JS_COMMON
  var vin='$vin';
  var docs=ydbDocs();
  var scanned=0, canvasCount=0, best=null;
  for(var di=0; di<docs.length; di++){
    var doc=docs[di];
    try{ canvasCount+=doc.querySelectorAll('canvas').length; }catch(e){}
    if(!doc.body) continue;
    // 输入框值里正好是 VIN（编辑框/公式栏）也算找到，但优先级低于单元格文本
    var walker=doc.createTreeWalker(doc.body, 4, null);
    var node;
    while((node=walker.nextNode()) && scanned<30000){
      scanned++;
      var text=(node.nodeValue||'').toUpperCase();
      if(text.indexOf(vin)<0) continue;
      var el=node.parentElement;
      // 向上找最小的可见祖先；整页大容器不算精确定位
      var cand=null, cur=el;
      for(var up=0; up<5 && cur && cur!==doc.body; up++){
        if(ydbVisible(cur)){
          var r=cur.getBoundingClientRect();
          var vw=doc.defaultView.innerWidth||0, vh=doc.defaultView.innerHeight||0;
          // 只认 A 列区域（左侧）：其它列里的相同文字不算定位
          if(r.width<=vw*0.92 && r.height<=vh*0.5 && r.left<=vw*0.45){ cand=cur; break; }
        }
        cur=cur.parentElement;
      }
      if(!cand) continue;
      var exact=(node.nodeValue||'').trim().toUpperCase()===vin;
      var score=exact?2:1;
      if(!best || score>best.score) best={el:cand, node:node, score:score, doc:doc};
      if(exact) break;
    }
    if(best && best.score===2) break;
  }
  if(!best) return 'notfound|docs='+docs.length+';textNodes='+scanned+';canvas='+canvasCount;
  var el=best.el;
  try{ el.scrollIntoView({block:'center', inline:'center'}); }catch(e){}
  try{
    var sel=best.doc.defaultView.getSelection();
    var range=best.doc.createRange();
    range.selectNodeContents(best.node);
    sel.removeAllRanges(); sel.addRange(range);
  }catch(e){}
  var oldOutline=el.style.outline, oldBg=el.style.backgroundColor,
      oldShadow=el.style.boxShadow;
  el.style.outline='3px solid #f59e0b';
  el.style.backgroundColor='rgba(245,158,11,0.35)';
  el.style.boxShadow='0 0 0 4px rgba(245,158,11,0.45)';
  setTimeout(function(){
    try{ el.style.outline=oldOutline; el.style.backgroundColor=oldBg;
      el.style.boxShadow=oldShadow; }catch(e){}
  }, 8000);
  return 'found|'+ydbDesc(el);
  }catch(e){ return 'error|'+(e && e.message ? e.message : e); }
})()
"""

/** ②-a 合成 Ctrl+F：派发给文档/正文/当前焦点/最大 canvas 及同源 iframe。 */
private fun ydbCtrlFJs(): String = """
(function(){
  try{
  $YDB_JS_COMMON
  var sent=0;
  ydbDocs().forEach(function(doc){
    var targets=[];
    try{
      var canvases=doc.querySelectorAll('canvas'), big=null, bigArea=0;
      for(var i=0;i<canvases.length;i++){
        var r=canvases[i].getBoundingClientRect();
        if(r.width*r.height>bigArea){ bigArea=r.width*r.height; big=canvases[i]; }
      }
      if(big){ try{ big.focus({preventScroll:true}); }catch(e){} targets.push(big); }
    }catch(e){}
    if(doc.activeElement) targets.push(doc.activeElement);
    if(doc.body) targets.push(doc.body);
    targets.push(doc);
    targets.forEach(function(t){
      ['keydown','keypress','keyup'].forEach(function(type){
        try{
          var ev=new KeyboardEvent(type,{key:'f', code:'KeyF', keyCode:70,
            which:70, ctrlKey:true, bubbles:true, cancelable:true});
          try{ Object.defineProperty(ev,'keyCode',{get:function(){return 70;}}); }catch(e){}
          try{ Object.defineProperty(ev,'which',{get:function(){return 70;}}); }catch(e){}
          t.dispatchEvent(ev); sent++;
        }catch(e){}
      });
    });
  });
  return 'sent|events='+sent;
  }catch(e){ return 'error|'+(e && e.message ? e.message : e); }
})()
"""

/** ②-b 找 Ctrl+F 打开的查找框填 VIN 回车：按提示词/焦点/位置打分，
 *  排除名称框、公式栏和业务 VIN 框，免得填错框。 */
private fun ydbFillFindBoxJs(vin: String): String = """
(function(){
  try{
  $YDB_JS_COMMON
  var vin='$vin';
  var cellRef=/^\$?[A-Za-z]{1,3}\$?[0-9]+(:\$?[A-Za-z]{1,3}\$?[0-9]+)?$/;
  var scored=[];
  ydbInputs().forEach(function(el){
    var tag=(el.tagName||'').toUpperCase();
    var type=((el.getAttribute && el.getAttribute('type'))||'').toLowerCase();
    if(tag==='INPUT' && ['password','hidden','checkbox','radio','file','button','submit']
        .indexOf(type)>=0) return;
    if(el.disabled || el.readOnly || !ydbVisible(el)) return;
    var hint=ydbHint(el);
    var r=el.getBoundingClientRect();
    var vw=el.ownerDocument.defaultView.innerWidth||0;
    var vh=el.ownerDocument.defaultView.innerHeight||0;
    var value=ydbInputValue(el).trim();
    var score=0;
    if(/查找|搜索|find|search/.test(hint)) score+=50;
    if(type==='search') score+=20;
    if(el.ownerDocument.activeElement===el) score+=30;
    if(value==='') score+=10;
    if(r.top<vh*0.4) score+=10;
    if(r.width>=80 && r.width<=460) score+=5;
    if(/名称|name-?box|公式|formula/.test(hint)) score-=70;
    if(cellRef.test(value)) score-=70;
    if(r.width>vw*0.6 && r.top<200) score-=50;
    if(/车架|vin/.test(hint)) score-=40;
    scored.push({el:el, score:score});
  });
  scored.sort(function(a,b){ return b.score-a.score; });
  var top=scored.slice(0,3).map(function(s){
    return ydbDesc(s.el)+':'+s.score; }).join(' ; ');
  if(!scored.length || scored[0].score<30)
    return 'noinput|candidates='+(top||'无');
  var el=scored[0].el;
  ydbFill(el, vin);
  ydbEnter(el);
  return 'filled|'+ydbDesc(el)+':'+scored[0].score;
  }catch(e){ return 'error|'+(e && e.message ? e.message : e); }
})()
"""

/** ②-c 回车后核对查找结果：明确未找到 / 计数大于 0 / 高亮或选区命中。
 *  都判不准时回 unknown，由调用方按“查找框已打开填入”处理，不误报定位成功。 */
private fun ydbVerifyFindJs(vin: String): String = """
(function(){
  try{
  $YDB_JS_COMMON
  var vin='$vin';
  var notFound=false, countHit='', highlight=0, selectionHit=false;
  ydbDocs().forEach(function(doc){
    try{
      var sel=doc.defaultView.getSelection();
      if(sel && (sel.toString()||'').toUpperCase().indexOf(vin)>=0) selectionHit=true;
    }catch(e){}
    try{
      var hl=doc.querySelectorAll(
        '[class*="highlight"],[class*="find-match"],[class*="search-result"],[class*="match-cell"]');
      for(var i=0;i<hl.length;i++) if(ydbVisible(hl[i])) highlight++;
    }catch(e){}
    try{
      var els=doc.querySelectorAll('div, span, p, button');
      for(var j=0;j<els.length;j++){
        var t=((els[j].innerText||els[j].textContent||'')+'').trim();
        if(!t || t.length>80 || !ydbVisible(els[j])) continue;
        if(/未找到|没有找到|找不到|无结果|没有结果|0\s*\/\s*0/.test(t)) notFound=true;
        var m=t.match(/([0-9]+)\s*\/\s*([0-9]+)/);
        if(m && parseInt(m[2],10)>0) countHit=t.substring(0,30);
        var m2=t.match(/(?:共|找到)\s*([0-9]+)\s*(?:个|处|条)/);
        if(m2 && parseInt(m2[1],10)>0) countHit=t.substring(0,30);
      }
    }catch(e){}
  });
  if(countHit || selectionHit || highlight>0)
    return 'found|count='+(countHit||'-')+';highlight='+highlight
      +';selection='+(selectionHit?'有':'无');
  if(notFound) return 'notfound|查找框显示未找到';
  return 'unknown|highlight=0;无计数显示';
  }catch(e){ return 'error|'+(e && e.message ? e.message : e); }
})()
"""

/** 选 A 列（1.5.23，只搜 A 列车架号列）：名称框填 A:A 回车选中整列，
 *  再打开查找，让查找尽量限定在 A 列；名称框找不到就跳过这步。
 *  只选中不改表。 */
private fun ydbSelectColumnAJs(): String = """
(function(){
  try{
  $YDB_JS_COMMON
  var cellRef=/^\$?[A-Za-z]{1,3}\$?[0-9]+(:\$?[A-Za-z]{1,3}\$?[0-9]+)?$/;
  var scored=[];
  ydbInputs().forEach(function(el){
    var tag=(el.tagName||'').toUpperCase();
    if(tag!=='INPUT') return;
    var type=((el.getAttribute && el.getAttribute('type'))||'').toLowerCase();
    if(['password','hidden','checkbox','radio','file','button','submit']
        .indexOf(type)>=0) return;
    if(el.disabled || el.readOnly || !ydbVisible(el)) return;
    var hint=ydbHint(el);
    var r=el.getBoundingClientRect();
    var vw=el.ownerDocument.defaultView.innerWidth||0;
    var value=ydbInputValue(el).trim();
    var score=0;
    if(/名称|name-?box/.test(hint)) score+=50;
    if(cellRef.test(value)) score+=50;
    if(r.top<240) score+=15;
    if(r.left<vw*0.45) score+=15;
    if(r.width<=300) score+=10;
    if(/公式|formula|查找|搜索|find|search/.test(hint)) score-=80;
    if(r.width>vw*0.5) score-=50;
    scored.push({el:el, score:score, value:value});
  });
  scored.sort(function(a,b){ return b.score-a.score; });
  if(!scored.length || scored[0].score<50)
    return 'nonamebox|没找到名称框，跳过选A列';
  ydbFill(scored[0].el, 'A:A');
  ydbEnter(scored[0].el);
  return 'selected|已选A列，原名称框=' + scored[0].value;
  }catch(e){ return 'error|' + (e && e.message ? e.message : e); }
})()
"""

/** 核对查找落点列（1.5.23）：名称框显示当前单元格引用，列不是 A
 *  说明命中的不是车架号列，按没定位上处理继续本地 A 列搜索；
 *  读不到名称框回 unknown，不误杀查找结果。 */
private fun ydbVerifyColumnAJs(): String = """
(function(){
  try{
  $YDB_JS_COMMON
  var cellRef=/^\$?([A-Za-z]{1,3})\$?([0-9]+)$/;
  var best=null, bestScore=-1;
  ydbInputs().forEach(function(el){
    if((el.tagName||'').toUpperCase()!=='INPUT') return;
    if(!ydbVisible(el)) return;
    var hint=ydbHint(el);
    var r=el.getBoundingClientRect();
    var value=ydbInputValue(el).trim();
    var score=0;
    if(/名称|name-?box/.test(hint)) score+=50;
    if(cellRef.test(value)) score+=50;
    if(r.top<240) score+=15;
    if(r.width<=300) score+=10;
    if(/查找|搜索|find|search/.test(hint)) score-=80;
    if(score>bestScore){ bestScore=score; best=el; }
  });
  if(!best || bestScore<50) return 'unknown|读不到名称框';
  var now=ydbInputValue(best).trim();
  var m=now.match(cellRef);
  if(!m) return 'unknown|名称框现值=' + now.substring(0,20);
  if(m[1].toUpperCase()==='A') return 'colA|落点' + now;
  return 'wrongcol|落点' + now + '不在A列';
  }catch(e){ return 'error|' + (e && e.message ? e.message : e); }
})()
"""

/** 1.5.23 本地搜索共用深搜：遍历页面数据模型 / 接口返回的 JSON，
 *  找含完整 VIN（或后6位）的单元格，并把同一行其它单元格一起带回。
 *  只读遍历，不改任何数据；带节点预算和去重，防大表卡死。 */
private const val YDB_DEEP_JS = """
function ydbNorm(s){ return String(s).toUpperCase().replace(/[\s\-]/g,''); }
function ydbScalar(v){
  if(v===null || v===undefined) return '';
  var t=typeof v;
  if(t==='string') return v;
  if(t==='number' || t==='boolean') return String(v);
  if(Array.isArray(v)){
    var parts=[];
    for(var i=0;i<v.length && i<8;i++){ var s=ydbScalar(v[i]); if(s) parts.push(s); }
    return parts.join(' ');
  }
  if(t==='object'){
    var keys=['v','value','text','content','displayValue','name','title','label'];
    for(var k=0;k<keys.length;k++){
      var val=v[keys[k]];
      if(typeof val==='string' && val) return val;
      if(typeof val==='number') return String(val);
    }
  }
  return '';
}
function ydbRowCells(arr){
  var out=[];
  for(var i=0;i<arr.length && out.length<40;i++)
    out.push(ydbScalar(arr[i]).substring(0,100));
  while(out.length && !out[out.length-1]) out.pop();
  return out;
}
function ydbDeepSearch(roots, vin, source){
  // 只搜 A 列（车架号列）：命中必须落在第 1 列，整行其它列只作显示，
  // 不拿其它列里的相同字符串当结果（Ws 圈定 A 列）。
  var vin6=vin.substring(vin.length-6);
  var full=[], last6=[], seen={}, scanned=0, budget=250000;
  var visited=(typeof WeakSet!=='undefined') ? new WeakSet() : null;
  function addMatch(list, row, header, rowIndex){
    if(list.length>=8) return;
    var clean=row.filter(function(c){ return c!==''; });
    if(!clean.length) return;
    var key=clean.join('|').substring(0,300);
    if(seen[key]) return;
    seen[key]=1;
    list.push({row:row, header:header||[], rowIndex:rowIndex,
      colIndex:0, source:source});
  }
  function checkA(str, row, header, rowIndex){
    if(!str || str.length<6 || str.length>160) return;
    var norm=ydbNorm(str);
    if(norm.indexOf(vin)>=0) addMatch(full, row, header, rowIndex);
    else if(str.length<=48 && norm.indexOf(vin6)>=0)
      addMatch(last6, row, header, rowIndex);
  }
  function maxColOf(node, inherited){
    var cand=[node.maxcol, node.maxCol, node.colCount, node.columnCount,
      node.maxColumn];
    try{
      if(node.data && typeof node.data==='object')
        cand.push(node.data.maxcol, node.data.maxCol, node.data.colCount);
    }catch(e){}
    for(var i=0;i<cand.length;i++)
      if(typeof cand[i]==='number' && cand[i]>0 && cand[i]<1000)
        return cand[i];
    return inherited||0;
  }
  function walk(node, depth, parentArr, indexInParent, maxCol){
    if(scanned>budget || depth>14) return;
    if(node===null || node===undefined) return;
    var t=typeof node;
    if(t!=='object') return;
    if(visited){
      if(visited.has(node)) return;
      visited.add(node);
    }
    scanned++;
    if(Array.isArray(node)){
      // 数组行：只查第 1 格（A 列），父数组首行当表头，整行带回显示
      var header=[];
      if(parentArr && indexInParent>0 && Array.isArray(parentArr[0]))
        header=ydbRowCells(parentArr[0]);
      if(node.length && !Array.isArray(node[0])){
        var first=node[0];
        var firstText=(typeof first==='string') ? first : ydbScalar(first);
        checkA(firstText, ydbRowCells(node), header, indexInParent);
      }
      for(var j=0;j<node.length && scanned<=budget;j++)
        walk(node[j], depth+1, node, j, maxCol);
    }else{
      var keys=[];
      try{ keys=Object.keys(node); }catch(e){ return; }
      var effMaxCol=maxColOf(node, maxCol);
      // 单元格索引图（键=row*列数+col，腾讯 dop-api 常见格式）：
      // 只认 col=0 的键，整行按同行键序拼回
      var numericKeys=keys.filter(function(k){ return /^[0-9]+$/.test(k); });
      if(effMaxCol>0 && numericKeys.length>=2
          && numericKeys.length>=keys.length*0.6){
        numericKeys.forEach(function(k){
          var idx=parseInt(k,10);
          if(idx%effMaxCol!==0) return;
          var rowIndex=Math.floor(idx/effMaxCol);
          var cellText=ydbScalar(node[k]);
          if(!cellText || cellText.length<6) return;
          var row=[];
          for(var c=0;c<effMaxCol && c<40;c++){
            var v=node[String(rowIndex*effMaxCol+c)];
            row.push(ydbScalar(v).substring(0,100));
          }
          while(row.length && !row[row.length-1]) row.pop();
          checkA(cellText, row, [], rowIndex);
        });
      }else if(keys.length>1){
        // 对象行：只查首字段（A 列），整组键值带回显示，表头用键名
        var vals=[], hdrs=[];
        for(var k2=0;k2<keys.length && vals.length<40;k2++){
          vals.push(ydbScalar(node[keys[k2]]).substring(0,100));
          hdrs.push(String(keys[k2]).substring(0,30));
        }
        var isCellObj=parentArr && keys.length<=3
          && (keys.indexOf('v')>=0 || keys.indexOf('value')>=0
            || keys.indexOf('text')>=0);
        var firstVal=node[keys[0]];
        if(!isCellObj && (typeof firstVal==='string'
            || typeof firstVal==='number'))
          checkA(vals[0], vals, hdrs, indexInParent);
      }
      for(var m=0;m<keys.length && scanned<=budget;m++){
        var child=node[keys[m]];
        if(child && typeof child==='object')
          walk(child, depth+1, null, -1, effMaxCol);
      }
    }
  }
  roots.forEach(function(r){ try{ walk(r, 0, null, -1, 0); }catch(e){} });
  return {full:full, last6:last6, scanned:scanned};
}
function ydbModelRoots(){
  var names=['SpreadsheetApp','clientVars','PublishStaticData',
    '__INITIAL_STATE__','__NEXT_DATA__'];
  var roots=[], found=[];
  names.forEach(function(n){
    try{
      if(window[n]!==undefined && window[n]!==null){
        roots.push(window[n]); found.push(n);
      }
    }catch(e){}
  });
  try{
    var keys=Object.keys(window);
    for(var i=0;i<keys.length && found.length<12;i++){
      if(/spreadsheet|workbook|sheetapp/i.test(keys[i])
          && names.indexOf(keys[i])<0){
        try{
          var v=window[keys[i]];
          if(v && typeof v==='object'){ roots.push(v); found.push(keys[i]); }
        }catch(e){}
      }
    }
  }catch(e){}
  return {roots:roots, names:found};
}
"""

/** 页面探查（1.5.23）：视口宽、canvas、查找入口、内部全局对象、
 *  dop-api 请求痕迹，只回结构信息不回表格文字。 */
private fun ydbProbeJs(): String = """
(function(){
  try{
  $YDB_JS_COMMON
  $YDB_DEEP_JS
  var canvas=0;
  try{ canvas=document.querySelectorAll('canvas').length; }catch(e){}
  var findEntry=0;
  try{
    var els=document.querySelectorAll('button, a, div, span, li');
    for(var i=0;i<els.length;i++){
      var t=((els[i].getAttribute && (els[i].getAttribute('aria-label')
        || els[i].getAttribute('title'))) || els[i].textContent || '').trim();
      if(t==='查找' || t==='查找和替换' || t==='Find'){
        var r=els[i].getBoundingClientRect();
        if(r.width>0 && r.width<220 && r.height>0 && r.height<90) findEntry++;
      }
    }
  }catch(e){}
  var dop=0;
  try{
    var res=performance.getEntriesByType('resource');
    for(var j=0;j<res.length;j++)
      if(res[j].name.indexOf('/dop-api/')>=0) dop++;
  }catch(e){}
  var model=ydbModelRoots();
  return 'innerWidth=' + (window.innerWidth||0)
    + ';canvas=' + canvas
    + ';查找入口=' + findEntry
    + ';dop-api请求=' + dop
    + ';内部对象=' + (model.names.join(',') || '无')
    + ';ready=' + document.readyState
    + (location.href.indexOf('login')>=0 ? ';疑似登录页' : '');
  }catch(e){ return 'error|' + (e && e.message ? e.message : e); }
})()
"""

/** 切电脑版/恢复手机版（1.5.23）：改 viewport meta 为宽 1280 并派发
 *  resize，让腾讯文档按桌面宽度布局出工具栏/查找入口；恢复时还原。 */
private fun ydbDesktopViewportJs(desktop: Boolean): String = """
(function(){
  try{
    var meta=document.querySelector('meta[name="viewport"]');
    if(!meta){
      meta=document.createElement('meta');
      meta.setAttribute('name','viewport');
      (document.head||document.documentElement).appendChild(meta);
    }
    if(${if (desktop) "true" else "false"}){
      if(window.__ydbOrigViewport===undefined)
        window.__ydbOrigViewport=meta.getAttribute('content')||'';
      meta.setAttribute('content','width=1280');
    }else{
      meta.setAttribute('content',
        window.__ydbOrigViewport || 'width=device-width, initial-scale=1');
    }
    try{ window.dispatchEvent(new Event('resize')); }catch(e){}
    try{ window.dispatchEvent(new Event('orientationchange')); }catch(e){}
    return 'ok|innerWidth=' + (window.innerWidth||0);
  }catch(e){ return 'error|' + (e && e.message ? e.message : e); }
})()
"""

/** 点电脑版工具栏的「查找」入口（1.5.23）：找可见小元素文字/标题
 *  正好是查找的，点最小的那个打开查找框。只点查找，不点其它按钮。 */
private fun ydbClickFindEntryJs(): String = """
(function(){
  try{
  $YDB_JS_COMMON
  var best=null, bestArea=0;
  var els=document.querySelectorAll('button, a, div, span, li, [role="button"]');
  for(var i=0;i<els.length;i++){
    var el=els[i];
    var label=((el.getAttribute && (el.getAttribute('aria-label')
      || el.getAttribute('title'))) || '').trim();
    var text=(el.textContent||'').trim();
    if(label!=='查找' && label!=='查找和替换' && text!=='查找'
        && text!=='查找和替换') continue;
    if(!ydbVisible(el)) continue;
    var r=el.getBoundingClientRect();
    if(r.width<=0 || r.width>260 || r.height<=0 || r.height>100) continue;
    var area=r.width*r.height;
    if(!best || area<bestArea){ best=el; bestArea=area; }
  }
  if(!best) return 'noentry|没找到查找入口';
  try{ best.click(); }catch(e){
    ['pointerdown','mousedown','pointerup','mouseup','click'].forEach(function(type){
      try{ best.dispatchEvent(new MouseEvent(type,{bubbles:true})); }catch(e2){}
    });
  }
  return 'clicked|' + ydbDesc(best);
  }catch(e){ return 'error|' + (e && e.message ? e.message : e); }
})()
"""

/** 探查腾讯文档内部 JS 查找 API（1.5.23）：枚举 SpreadsheetApp /
 *  workbook / 当前工作表上名字像查找的方法，只调用白名单里的
 *  show/open/find/search 类只读方法，其余只报名字进诊断。 */
private fun ydbInternalFindJs(vin: String): String = """
(function(){
  try{
  var vin='$vin';
  var roots=[];
  function addRoot(name, obj){
    if(obj && (typeof obj==='object' || typeof obj==='function'))
      roots.push({name:name, obj:obj});
  }
  try{ addRoot('SpreadsheetApp', window.SpreadsheetApp); }catch(e){}
  try{
    if(window.SpreadsheetApp) addRoot('workbook', window.SpreadsheetApp.workbook);
  }catch(e){}
  try{
    var wb=window.SpreadsheetApp && window.SpreadsheetApp.workbook;
    if(wb && typeof wb.getActiveSheet==='function')
      addRoot('activeSheet', wb.getActiveSheet());
    else if(wb && wb.activeSheet) addRoot('activeSheet', wb.activeSheet);
  }catch(e){}
  if(!roots.length) return 'none|内部对象不存在';
  var allow={showFind:1, openFind:1, showSearch:1, openSearch:1,
    find:1, search:1, findCells:1, searchCells:1, findText:1, searchText:1};
  var names=[], called=[];
  roots.forEach(function(root){
    var seen={};
    var cur=root.obj, depth=0;
    while(cur && depth<3){
      var keys=[];
      try{ keys=Object.getOwnPropertyNames(cur); }catch(e){}
      keys.forEach(function(k){
        if(seen[k]) return;
        seen[k]=1;
        if(!/find|search/i.test(k)) return;
        var fn=null;
        try{ fn=root.obj[k]; }catch(e){}
        if(typeof fn!=='function') return;
        names.push(root.name+'.'+k);
        if(allow[k] && called.length<4){
          try{
            if(/^show|^open/.test(k)) fn.call(root.obj);
            else fn.call(root.obj, vin);
            called.push(root.name+'.'+k);
          }catch(e){ called.push(root.name+'.'+k+'失败'); }
        }
      });
      try{ cur=Object.getPrototypeOf(cur); }catch(e){ cur=null; }
      depth++;
    }
  });
  return 'api|方法=' + (names.slice(0,12).join(',') || '无')
    + ';已调用=' + (called.join(',') || '无');
  }catch(e){ return 'error|' + (e && e.message ? e.message : e); }
})()
"""

/** 本地搜索①页面数据模型（1.5.23）：深搜 SpreadsheetApp.workbook /
 *  clientVars 等已加载数据，命中回整行 JSON。只读。 */
private fun ydbModelSearchJs(vin: String): String = """
(function(){
  try{
  $YDB_DEEP_JS
  var model=ydbModelRoots();
  if(!model.roots.length)
    return JSON.stringify({full:[],last6:[],scanned:0,roots:'无'});
  var r=ydbDeepSearch(model.roots, '$vin', '页面数据');
  r.roots=model.names.join(',');
  return JSON.stringify(r);
  }catch(e){
    return JSON.stringify({full:[],last6:[],scanned:0,
      roots:'error:' + (e && e.message ? e.message : e)});
  }
})()
"""

/** 本地搜索②接口取数（1.5.23，异步任务）：复用页面自己发过的
 *  dop-api/opendoc、get/sheet 请求地址（带登录态与 xsrf），只改行范围
 *  分段 GET 全表，在页面内深搜 VIN 整行；压缩数据尝试解压再搜。
 *  只 GET 只查不改表；结果放 window.__ydbLocalJob 供原生轮询。 */
private fun ydbDopSearchStartJs(vin: String): String = """
(function(){
  $YDB_DEEP_JS
  var vin='$vin';
  var job={done:false, progress:'准备接口取数…', result:'', error:''};
  window.__ydbLocalJob=job;
  function finish(obj){ job.result=JSON.stringify(obj); job.done=true; }
  (async function(){
    var notes=[];
    try{
      if(location.host.indexOf('docs.qq.com')<0
          && location.host.indexOf('doc.weixin.qq.com')<0){
        finish({full:[],last6:[],scanned:0,roots:'非腾讯文档域名，跳过接口'});
        return;
      }
      var templates=[];
      try{
        var res=performance.getEntriesByType('resource');
        var seenT={};
        for(var i=res.length-1;i>=0;i--){
          var name=res[i].name;
          if(name.indexOf('/dop-api/get/sheet')<0
              && name.indexOf('/dop-api/opendoc')<0) continue;
          try{
            var u=new URL(name);
            var key=u.pathname+'|'+(u.searchParams.get('padId')||'')
              +'|'+(u.searchParams.get('subId')||'')
              +'|'+(u.searchParams.get('id')||'');
            if(seenT[key]) continue;
            seenT[key]=1;
            templates.push(u);
          }catch(e){}
        }
      }catch(e){}
      templates.sort(function(a,b){
        var as=a.pathname.indexOf('get/sheet')>=0?0:1;
        var bs=b.pathname.indexOf('get/sheet')>=0?0:1;
        return as-bs;
      });
      if(!templates.length){
        // 页面没留下请求痕迹：按当前地址拼 opendoc 试一次（无 xsrf 可能失败）
        var m=location.pathname.match(/\/sheet\/([A-Za-z0-9]+)/);
        if(m){
          var tab=(location.search.match(/[?&]tab=([^&]+)/)||[])[1]||'BB08J2';
          templates.push(new URL(location.origin
            +'/dop-api/opendoc?tab='+tab+'&id='+m[1]
            +'&normal=1&outformat=1&wb=1&nowb=0&noEscape=1'));
          notes.push('无请求痕迹，拼opendoc试');
        }
      }
      if(!templates.length){
        finish({full:[],last6:[],scanned:0,roots:'没找到dop-api请求'});
        return;
      }
      var allFull=[], allLast6=[], totalScanned=0;
      async function tryDecompress(text){
        // 长 base64 串可能是 zlib/gzip 压缩的表格数据，解开再搜
        var candidates=[];
        var re=/[A-Za-z0-9+/=]{500,}/g, mm;
        while((mm=re.exec(text)) && candidates.length<6)
          candidates.push(mm[0]);
        for(var c=0;c<candidates.length;c++){
          var bin='';
          try{ bin=atob(candidates[c]); }catch(e){ continue; }
          var bytes=new Uint8Array(bin.length);
          for(var b=0;b<bin.length;b++) bytes[b]=bin.charCodeAt(b);
          var formats=['deflate','deflate-raw','gzip'];
          for(var f=0;f<formats.length;f++){
            try{
              if(typeof DecompressionStream==='undefined') return null;
              var stream=new Blob([bytes]).stream()
                .pipeThrough(new DecompressionStream(formats[f]));
              var out=await new Response(stream).text();
              if(out && out.length>20) return out;
            }catch(e){}
          }
        }
        return null;
      }
      function searchText(text, source){
        var parsed=null;
        var t=text.trim();
        var wrap=t.match(/^[A-Za-z_$][\w$]*\(([\s\S]*)\)\s*;?$/);
        if(wrap) t=wrap[1];
        try{ parsed=JSON.parse(t); }catch(e){}
        if(parsed){
          var r=ydbDeepSearch([parsed], vin, source);
          totalScanned+=r.scanned;
          allFull=allFull.concat(r.full);
          allLast6=allLast6.concat(r.last6);
          var maxRow=-1;
          try{
            if(parsed.data && typeof parsed.data.maxrow==='number')
              maxRow=parsed.data.maxrow;
          }catch(e){}
          return maxRow;
        }
        // 解析不了的原文无法判定列号，按只搜 A 列规则不拿原文乱匹配
        return -1;
      }
      for(var ti=0; ti<templates.length && ti<2 && !allFull.length; ti++){
        var tpl=templates[ti];
        notes.push(tpl.pathname);
        for(var start=0; start<10000 && !allFull.length; start+=2000){
          var url=new URL(tpl.toString());
          url.searchParams.set('startrow', String(start));
          url.searchParams.set('endrow', String(start+1999));
          url.searchParams.delete('callback');
          job.progress='接口取数 '+(start+1)+'–'+(start+2000)+' 行…';
          var resp=null, text='';
          try{
            resp=await fetch(url.toString(),
              {credentials:'include', headers:{'Accept':'application/json'}});
            text=await resp.text();
          }catch(e){
            notes.push('fetch失败:'+(e && e.message ? e.message : e));
            break;
          }
          if(!resp.ok || !text){
            notes.push('HTTP '+resp.status);
            break;
          }
          var maxRow=searchText(text, '接口数据');
          if(!allFull.length && text.toUpperCase().indexOf(vin)<0){
            var plain=await tryDecompress(text);
            if(plain) maxRow=searchText(plain, '接口数据(解压)');
          }
          if(maxRow>=0 && start+2000>maxRow) break;
          if(text.length<200 && start>0) break;
        }
      }
      finish({full:allFull.slice(0,8), last6:allLast6.slice(0,8),
        scanned:totalScanned, roots:notes.join(';')});
    }catch(e){
      job.error=String(e && e.message ? e.message : e);
      finish({full:[],last6:[],scanned:0,roots:'error:'+job.error});
    }
  })();
  return 'started';
})()
"""

/** 轮询接口取数任务：未完成回 progress，完成回结果 JSON。 */
private const val YDB_DOP_POLL_JS = """
(function(){
  var job=window.__ydbLocalJob;
  if(!job) return 'none|任务不存在';
  if(!job.done) return 'running|' + (job.progress||'');
  return 'done|' + (job.result||'');
})()
"""

/** 列号转字母（0=A）。 */
private fun ydbColLetter(index: Int): String {
    var n = index + 1
    var s = ""
    while (n > 0) {
        val rem = (n - 1) % 26
        s = ('A' + rem) + s
        n = (n - 1) / 26
    }
    return s.ifEmpty { "?" }
}

/** 本地搜索结果 JSON 转弹窗文字：有完整 VIN 命中优先，否则后6位命中
 *  并注明请核对。无命中回 null，note 带扫描量/来源供诊断。 */
private fun formatYdbLocalResult(json: String, vin: String): Pair<String, String>? {
    return try {
        val obj = org.json.JSONObject(json)
        val full = obj.optJSONArray("full")
        val last6 = obj.optJSONArray("last6")
        val useFull = full != null && full.length() > 0
        val arr = if (useFull) full else last6
        if (arr == null || arr.length() == 0) return null
        val sb = StringBuilder()
        sb.append(if (useFull) "完整车架号：" else "后6位匹配（请核对完整车架号）：")
            .append(vin).append("\n")
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val row = m.optJSONArray("row") ?: continue
            val header = m.optJSONArray("header")
            val rowIndex = m.optInt("rowIndex", -1)
            val source = m.optString("source")
            sb.append("\n—— 第 ").append(i + 1).append(" 条")
            if (rowIndex >= 0) sb.append("（表内约第 ").append(rowIndex + 1).append(" 行）")
            if (source.isNotEmpty()) sb.append(" · ").append(source)
            sb.append(" ——\n")
            for (c in 0 until row.length()) {
                val value = row.optString(c).trim()
                if (value.isEmpty()) continue
                val label = header?.optString(c)?.trim().orEmpty()
                    .ifEmpty { ydbColLetter(c) + "列" }
                sb.append(label).append("：").append(value).append("\n")
            }
        }
        sb.append("\n只查不改表。")
        Pair(if (useFull) "查到整行信息" else "后6位查到整行信息", sb.toString().trim())
    } catch (e: Exception) {
        null
    }
}

/** 本地搜索结果的简短说明（扫描节点数/来源），进诊断日志。 */
private fun ydbLocalNote(json: String): String {
    return try {
        val obj = org.json.JSONObject(json)
        "扫描" + obj.optInt("scanned", 0) + "节点，来源:" +
            obj.optString("roots").ifEmpty { "-" } +
            "，完整命中" + (obj.optJSONArray("full")?.length() ?: 0) +
            "，后6位命中" + (obj.optJSONArray("last6")?.length() ?: 0)
    } catch (e: Exception) {
        "结果解析失败"
    }
}

/** evaluateJavascript 并等结果（超时回空串，调用方记进诊断继续下一步）。 */
private suspend fun evalJsForResult(webView: WebView, js: String): String {
    val raw = withTimeoutOrNull(4000) {
        suspendCancellableCoroutine<String> { cont ->
            webView.post {
                try {
                    webView.evaluateJavascript(js) { result ->
                        if (cont.isActive) cont.resume(result ?: "")
                    }
                } catch (e: Exception) {
                    if (cont.isActive) cont.resume("")
                }
            }
        }
    } ?: return "timeout|脚本超时无返回"
    val t = raw.trim()
    if (t.isEmpty() || t == "null") return "empty|脚本无返回"
    return try {
        org.json.JSONTokener(t).nextValue()?.toString() ?: t
    } catch (e: Exception) {
        unquoteJsString(t)
    }
}

/** 预调表原 UA（与 makeWebView desktopUa 一致）与电脑版查找用的桌面 UA。 */
private const val YDB_ORIGINAL_UA =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15"
private const val YDB_DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

/** 荣威预调表：腾讯文档，应用内微信扫码登录不跳微信，手动粘贴。
 *  1.5.22 加「扫码搜索」；1.5.23 换方案（真机证实手机版 canvas 渲染、
 *  DOM 无单元格文字、合成 Ctrl+F 打不开查找框、手机版无查找入口）：
 *  只搜 A 列车架号列、定位对应行。扫码后依次：①DOM 查找（只认左侧
 *  A 列区域）②自动切电脑版（宽视口，必要时桌面 UA 重载）→ 名称框选
 *  A:A 整列 → 点查找入口/合成 Ctrl+F 填完整 VIN 回车，核对计数与落点
 *  列=A ③探查腾讯文档内部 JS 查找 API 并调用白名单只读方法
 *  ④本地兜底：页面数据模型 + dop-api 接口分段取数，只认 A 列命中，
 *  弹窗显示整行信息。只查不改表；全失败弹简洁诊断并复制 VIN。 */
@Composable
fun YuDiaoModule() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val webView = remember { makeWebView(context, desktopUa = true) }
    DisposeWebViewOnRelease(webView)
    var scanning by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var searchStage by remember { mutableStateOf("") }
    var diagnoseText by remember { mutableStateOf<String?>(null) }
    var resultDialog by remember { mutableStateOf<Pair<String, String>?>(null) }
    var desktopForced by remember { mutableStateOf(false) }
    val desktopState = rememberUpdatedState(desktopForced)

    fun restoreMobile() {
        // 恢复手机版视口与原 UA（不重载，登录态与当前页不动）
        webView.post {
            webView.evaluateJavascript(ydbDesktopViewportJs(false), null)
            webView.settings.userAgentString = YDB_ORIGINAL_UA
        }
        desktopForced = false
    }

    suspend fun waitSheetReady(maxMs: Long): String {
        var waited = 0L
        var last = ""
        while (waited < maxMs) {
            last = evalJsForResult(webView, ydbProbeJs())
            if (last.contains("ready=complete") && !last.contains("canvas=0;"))
                return last
            delay(700)
            waited += 700
        }
        return last
    }

    fun runSearch(vin: String) {
        if (searching) return
        searching = true
        scope.launch {
            val log = mutableListOf<String>()
            // 电脑版查找一轮：选 A 列 → 查找入口/Ctrl+F → 填 VIN → 核对
            // 回 found（A 列定位）/ unknown（查找框已填入看结果）/
            // notfound（明确未找到）/ noinput（查找框没打开）
            suspend fun tryDesktopFind(label: String): String {
                searchStage = "电脑版查找A列…"
                val selectA = evalJsForResult(webView, ydbSelectColumnAJs())
                log.add("$label 选A列: $selectA")
                if (selectA.startsWith("selected|")) delay(500)
                var fillFind = ""
                val entry = evalJsForResult(webView, ydbClickFindEntryJs())
                log.add("$label 查找入口: $entry")
                if (entry.startsWith("clicked|")) {
                    delay(700)
                    fillFind = evalJsForResult(webView, ydbFillFindBoxJs(vin))
                    log.add("$label 查找框填入: $fillFind")
                }
                if (!fillFind.startsWith("filled|")) {
                    val ctrlF = evalJsForResult(webView, ydbCtrlFJs())
                    log.add("$label Ctrl+F: $ctrlF")
                    delay(700)
                    fillFind = evalJsForResult(webView, ydbFillFindBoxJs(vin))
                    log.add("$label 查找框填入(Ctrl+F后): $fillFind")
                }
                if (!fillFind.startsWith("filled|")) return "noinput"
                delay(900)
                val verify = evalJsForResult(webView, ydbVerifyFindJs(vin))
                log.add("$label 查找核对: $verify")
                if (verify.startsWith("found|")) {
                    val col = evalJsForResult(webView, ydbVerifyColumnAJs())
                    log.add("$label 落点列核对: $col")
                    // 落点不在 A 列：命中的不是车架号列，继续本地 A 列搜索
                    if (col.startsWith("wrongcol|")) return "notfound"
                    return "found"
                }
                if (verify.startsWith("unknown|")) return "unknown"
                return "notfound"
            }
            try {
                val url = webView.url ?: ""
                if (url.isEmpty() || url == "about:blank") {
                    log.add("表格还没打开（页面未加载）")
                } else {
                    val probe0 = evalJsForResult(webView, ydbProbeJs())
                    log.add("探查: $probe0")
                    if (probe0.contains("疑似登录页")) {
                        log.add("先在预调表登录并打开表格再扫码搜索")
                    } else {
                        // ① DOM 查找，只认左侧 A 列区域
                        searchStage = "正在A列查找…"
                        val dom = evalJsForResult(webView, ydbDomFindJs(vin))
                        log.add("① DOM查找(A列区): $dom")
                        if (dom.startsWith("found|")) {
                            Toast.makeText(context, "已在预调表A列定位",
                                Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                        // ② 自动切电脑版（宽视口）再查找 A 列
                        searchStage = "切换电脑版查找…"
                        val desktop = evalJsForResult(
                            webView, ydbDesktopViewportJs(true))
                        desktopForced = true
                        log.add("② 切电脑版视口: $desktop")
                        delay(1000)
                        var findResult = tryDesktopFind("②")
                        if (findResult == "found") {
                            Toast.makeText(context, "已在预调表A列定位",
                                Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                        if (findResult == "unknown") {
                            Toast.makeText(context, "查找框已填入，请看查找结果",
                                Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                        // ③ 探查内部 JS 查找 API（白名单只读方法）
                        searchStage = "探查内部查找…"
                        val internal = evalJsForResult(
                            webView, ydbInternalFindJs(vin))
                        log.add("③ 内部JS查找API: $internal")
                        if (internal.contains("已调用=") &&
                            !internal.contains("已调用=无")) {
                            delay(800)
                            val fillFind = evalJsForResult(
                                webView, ydbFillFindBoxJs(vin))
                            log.add("③ 查找框填入: $fillFind")
                            if (fillFind.startsWith("filled|")) {
                                delay(900)
                                val verify = evalJsForResult(
                                    webView, ydbVerifyFindJs(vin))
                                log.add("③ 查找核对: $verify")
                                if (verify.startsWith("found|")) {
                                    val col = evalJsForResult(
                                        webView, ydbVerifyColumnAJs())
                                    log.add("③ 落点列核对: $col")
                                    if (!col.startsWith("wrongcol|")) {
                                        Toast.makeText(context,
                                            "已在预调表A列定位",
                                            Toast.LENGTH_SHORT).show()
                                        return@launch
                                    }
                                }
                            }
                        }
                        // 查找框始终打不开：桌面 UA 重载一次让页面按电脑版
                        // 初始化，再查找一轮（登录 Cookie 不动）
                        if (findResult == "noinput") {
                            searchStage = "电脑版重载查找…"
                            log.add("② 查找框没打开，桌面UA重载")
                            webView.post {
                                webView.settings.userAgentString =
                                    YDB_DESKTOP_UA
                                webView.reload()
                            }
                            delay(1200)
                            val probe1 = waitSheetReady(15000)
                            log.add("② 重载后探查: $probe1")
                            evalJsForResult(webView, ydbDesktopViewportJs(true))
                            delay(1000)
                            findResult = tryDesktopFind("②重载")
                            if (findResult == "found") {
                                Toast.makeText(context, "已在预调表A列定位",
                                    Toast.LENGTH_SHORT).show()
                                return@launch
                            }
                            if (findResult == "unknown") {
                                Toast.makeText(context,
                                    "查找框已填入，请看查找结果",
                                    Toast.LENGTH_SHORT).show()
                                return@launch
                            }
                        }
                        // ④ 本地兜底一：页面已加载数据模型，只认 A 列
                        searchStage = "本地搜索A列…"
                        val modelJson = evalJsForResult(
                            webView, ydbModelSearchJs(vin))
                        log.add("④ 本地搜索(页面数据,A列): " +
                            ydbLocalNote(modelJson))
                        formatYdbLocalResult(modelJson, vin)?.let { result ->
                            restoreMobile()
                            resultDialog = result
                            return@launch
                        }
                        // ④ 本地兜底二：dop-api 接口分段取数，只认 A 列
                        searchStage = "接口取数搜索A列…"
                        evalJsForResult(webView, ydbDopSearchStartJs(vin))
                        var dopJson = ""
                        var polls = 0
                        while (polls < 60) {
                            delay(500)
                            polls++
                            val poll = evalJsForResult(webView, YDB_DOP_POLL_JS)
                            if (poll.startsWith("running|")) {
                                searchStage = poll.removePrefix("running|")
                                    .ifEmpty { "接口取数搜索A列…" }
                            } else if (poll.startsWith("done|")) {
                                dopJson = poll.removePrefix("done|")
                                break
                            } else {
                                log.add("④ 接口取数轮询: $poll")
                                break
                            }
                        }
                        if (dopJson.isNotEmpty()) {
                            log.add("④ 本地搜索(接口数据,A列): " +
                                ydbLocalNote(dopJson))
                            formatYdbLocalResult(dopJson, vin)?.let { result ->
                                restoreMobile()
                                resultDialog = result
                                return@launch
                            }
                        } else {
                            log.add("④ 接口取数超时或无结果")
                        }
                    }
                }
                // 都没定位上：恢复手机版，简洁诊断，VIN 复制兜底
                restoreMobile()
                context.copyText(vin)
                diagnoseText = "A列没定位上，完整车架号已复制到剪贴板，" +
                    "可手动查找粘贴。\n车架号后6位：" + vin.takeLast(6) +
                    "\n\n" + log.joinToString("\n")
            } finally {
                searching = false
                searchStage = ""
            }
        }
    }

    LaunchedEffect(Unit) {
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String,
                                       favicon: android.graphics.Bitmap?) {
                // 电脑版重载时尽早注入宽视口，让页面按桌面宽度初始化
                if (desktopState.value) {
                    view.evaluateJavascript(ydbDesktopViewportJs(true), null)
                }
            }
            override fun onPageFinished(view: WebView, url: String) {
                CookieManager.getInstance().flush()
                if (desktopState.value) {
                    view.evaluateJavascript(ydbDesktopViewportJs(true), null)
                }
            }
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val scheme = req.url.scheme ?: ""
                // weixin:// 等外部 scheme 一律拦下，登录只在应用内扫码
                return scheme !in listOf("http", "https")
            }
        }
        webView.loadUrl("https://docs.qq.com/sheet/DTnZTUGhXdHpzS01x?tab=BB08J2")
    }
    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
        // 扫码搜索入口：左下角悬浮钮，避开右侧快捷条和底部表格切换栏
        Column(modifier = Modifier.align(Alignment.BottomStart)
            .padding(start = 14.dp, bottom = 88.dp).zIndex(3f)) {
            if (desktopForced && !searching) {
                // 电脑版定位成功后保留桌面布局看高亮，手动恢复手机版
                OutlinedButton(onClick = { restoreMobile() }) {
                    Text("恢复手机版")
                }
                Spacer(Modifier.height(8.dp))
            }
            Button(onClick = { scanning = true }, enabled = !searching) {
                Icon(Icons.Filled.QrCodeScanner, contentDescription = null,
                    modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (searching) searchStage.ifEmpty { "查找中…" }
                    else "扫码搜索")
            }
        }
        if (scanning) {
            // 复用现有原生扫码：只认 17 位校验位 VIN，非 VIN 码忽略继续扫
            NativeScanOverlay(onCancel = { scanning = false }) { vin ->
                if (Vin.incompleteReason(vin) != null) return@NativeScanOverlay
                scanning = false
                runSearch(vin.uppercase())
            }
        }
    }
    resultDialog?.let { (title, body) ->
        AlertDialog(onDismissRequest = { resultDialog = null },
            title = { Text(title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(body, fontSize = 14.sp)
                }
            },
            confirmButton = {
                Button(onClick = { resultDialog = null; scanning = true }) {
                    Text("再扫一次")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        context.copyText(body)
                        Toast.makeText(context, "整行已复制",
                            Toast.LENGTH_SHORT).show()
                    }) { Text("复制整行") }
                    TextButton(onClick = { resultDialog = null }) {
                        Text("关闭")
                    }
                }
            })
    }
    diagnoseText?.let { text ->
        AlertDialog(onDismissRequest = { diagnoseText = null },
            title = { Text("扫码搜索诊断") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(text, fontSize = 13.sp)
                    TextButton(onClick = {
                        context.copyText(text)
                        Toast.makeText(context, "诊断已复制", Toast.LENGTH_SHORT).show()
                    }) { Text("复制诊断") }
                }
            },
            confirmButton = {
                Button(onClick = { diagnoseText = null; scanning = true }) {
                    Text("再扫一次")
                }
            },
            dismissButton = {
                TextButton(onClick = { diagnoseText = null }) { Text("关闭") }
            })
    }
}

@Composable
private fun ToolChip(text: String, onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(14.dp), color = Color.White.copy(alpha = 0.9f),
        shadowElevation = 2.dp, onClick = onClick) {
        Text(text, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
    }
}

/** 检测小条（底部，默认关闭，主页设置开关控制，同步 iOS 1.7.26）。 */
@Composable
private fun BoxScope.DiagStrip(text: String) {
    Surface(shape = RoundedCornerShape(50), color = Color.Black.copy(alpha = 0.72f),
        modifier = Modifier.align(Alignment.BottomCenter).zIndex(3f)
            .padding(bottom = 18.dp, start = 24.dp, end = 24.dp)) {
        Text(text, color = Color.White, fontSize = 13.sp, maxLines = 1,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    }
}

/** 扫码记录本地保存（上汽/鸿讯共用一份，含来源与扫码时页面）。
 *  存储行：时间|来源|完整VIN|页面（1.5.20 起加页面，旧三字段行照常读）。 */
fun saveWarehouseRecord(context: Context, source: String, vin: String, page: String = "") {
    try {
        val prefs = context.getSharedPreferences("workhub_records", Context.MODE_PRIVATE)
        val old = prefs.getString("list", "") ?: ""
        val cleanPage = page.replace("|", " ").replace("\n", " ").replace("\r", " ")
            .trim().take(40)
        val line = System.currentTimeMillis().toString() + "|" + source + "|" + vin +
            "|" + cleanPage
        val lines = (listOf(line) + old.split("\n").filter { it.isNotEmpty() }).take(1000)
        prefs.edit().putString("list", lines.joinToString("\n")).apply()
    } catch (e: Exception) { }
}

/** 一条仓储扫码记录（raw 为存储原行，删除时按原行精确删一条；
 *  page 为扫码时页面名，1.5.20 之前的旧记录为空）。 */
private data class WarehouseRecord(val timeMs: Long, val source: String, val vin: String,
                                   val page: String, val raw: String)

private fun loadWarehouseRecords(context: Context): List<WarehouseRecord> {
    val raw = context.getSharedPreferences("workhub_records", Context.MODE_PRIVATE)
        .getString("list", "") ?: ""
    return raw.split("\n").filter { it.isNotEmpty() }.mapNotNull { line ->
        val parts = line.split("|", limit = 4)
        if (parts.size < 3) null
        else WarehouseRecord(parts[0].toLongOrNull() ?: 0L, parts[1], parts[2],
            parts.getOrNull(3) ?: "", line)
    }
}

/** 本地扫码记录里完整 VIN 相同的记录（最新在前，上汽/鸿讯共用一份，
 *  跨来源也算）。1.5.21：正常扫码识别后查库显示之前数据（非阻塞，
 *  不拦截填入），扫码记录页「扫码查库」也用它。 */
private fun findWarehouseRecordsByVin(context: Context, vin: String): List<WarehouseRecord> =
    loadWarehouseRecords(context).filter { it.vin.equals(vin, ignoreCase = true) }

/** 「扫码查库」一次查询结果（只查不填、不记新记录）。 */
private data class WarehouseLookup(val vin: String, val matches: List<WarehouseRecord>)

// 扫码时页面名识别（对齐 iOS recordScan）：已知功能名优先，取不到记「未知页面」。
private val VWMS_KNOWN_PAGES = listOf("入库扫描", "入库检查", "下线扫描", "下线驳运",
    "入库驳运", "无计划移位（驳运）", "无计划移位(驳运)", "出库扫描", "库存查询")
private val HONGXUN_KNOWN_PAGES = listOf("移车待检", "入库任务", "出库任务", "入库",
    "出库", "库存查询", "车辆查询")

/** 抓当前网页页面名（上汽先用 hash 路由页名，再对齐 iOS 的标题/顶部功能名）。
 *  抓不到给「未知页面」；回调在主线程，拿到后才填入，页面不会被填入后跳转污染。 */
private fun captureWarehousePage(webView: WebView, known: List<String>,
                                 onPage: (String) -> Unit) {
    val knownJs = known.joinToString(",") { "'" + it + "'" }
    val js = """(function(){
      try{ if(typeof whHashPage==='function'){ var hp=whHashPage().page; if(hp) return hp; } }catch(e){}
      var known=[$knownJs];
      function norm(t){ return ((t||'')+'').replace(/[\s\u00a0\u3000]+/g,''); }
      var dt=norm(document.title||'');
      if(known.indexOf(dt)>=0) return dt;
      var topLimit=(window.innerHeight||0)*0.18;
      var els=document.querySelectorAll('div, span, p, h1, h2, h3, header, nav');
      for(var i=0;i<els.length;i++){
        var t=norm(els[i].innerText||els[i].textContent||'');
        if(known.indexOf(t)<0) continue;
        var r=els[i].getBoundingClientRect();
        if(r.width>0&&r.height>0&&r.top>=0&&r.top<=topLimit) return t;
      }
      return '';
    })()"""
    // 1.5.24：页面名只是记记录，填入不能被它卡住。1.5.20 起扫码填入
    // 改成等抓页面名回调才走，回调迟迟不回（网页 JS 忙/被暂停）时
    // 填入与自动确认整条链都不动；800ms 超时按未知页面先填。
    var delivered = false
    fun deliver(page: String) {
        if (delivered) return
        delivered = true
        onPage(if (page.isEmpty()) "未知页面" else page)
    }
    try {
        webView.postDelayed({ deliver("") }, 800)
        webView.evaluateJavascript(js) { result ->
            deliver(unquoteJsString(result))
        }
    } catch (e: Exception) {
        deliver("")
    }
}

/** evaluateJavascript 返回 JSON 引号字符串，还原成原文。 */
private fun unquoteJsString(result: String?): String {
    var t = (result ?: "").trim()
    if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) t = t.substring(1, t.length - 1)
    if (t == "null") return ""
    t = Regex("\\\\u([0-9a-fA-F]{4})").replace(t) { m ->
        m.groupValues[1].toInt(16).toChar().toString()
    }
    return t.replace("\\\"", "\"").replace("\\\\", "\\").trim()
}

/** 正常扫码查到旧记录时的非阻塞显示（1.5.21）：底部卡片显示总次数与
 *  最近 5 次（时间/来源/页面），12 秒自动消失，也可点关闭；不拦截、
 *  不延迟填入与自动确认，卡片以外区域照常操作。无记录时不显示此卡。 */
@Composable
private fun BoxScope.PreviousScanCard(lookup: WarehouseLookup, shownAt: Long,
                                      onClose: () -> Unit) {
    val fmt = remember { SimpleDateFormat("yyyy年M月d日 HH:mm:ss", Locale.CHINA) }
    LaunchedEffect(shownAt) { delay(12000); onClose() }
    Surface(shape = RoundedCornerShape(14.dp), color = Color(0xFF1F2937).copy(alpha = 0.94f),
        shadowElevation = 4.dp,
        modifier = Modifier.align(Alignment.BottomCenter).zIndex(8f)
            .fillMaxWidth().padding(horizontal = 14.dp, vertical = 64.dp)) {
        Row(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text("该车之前扫过 " + lookup.matches.size + " 次",
                    color = Color(0xFFFBBF24), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(lookup.vin, color = Color.White, fontSize = 13.sp)
                lookup.matches.take(5).forEach { r ->
                    Text(fmt.format(Date(r.timeMs)) + " · " + r.source + " · " +
                        r.page.ifEmpty { "未知页面" },
                        color = Color(0xFFD1D5DB), fontSize = 12.sp)
                }
                if (lookup.matches.size > 5)
                    Text("…等共 " + lookup.matches.size + " 次（只显示最近 5 次）",
                        color = Color(0xFF9CA3AF), fontSize = 12.sp)
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.Close, "关闭", tint = Color.White)
            }
        }
    }
}

/** 「扫码查库」结果（1.5.21）：只查本地扫码记录，不填入、不记新记录、
 *  不自动确认。有相同 VIN 显示总次数与最近 5 次（时间/来源/页面），
 *  没有显示无记录；可关闭或再扫一次。 */
@Composable
private fun WarehouseLookupDialog(lookup: WarehouseLookup,
                                  onRescan: () -> Unit, onClose: () -> Unit) {
    val fmt = remember { SimpleDateFormat("yyyy年M月d日 HH:mm:ss", Locale.CHINA) }
    val matches = lookup.matches
    AlertDialog(onDismissRequest = onClose,
        title = { Text(if (matches.isEmpty()) "无记录" else "查到之前记录") },
        text = {
            if (matches.isEmpty()) {
                Text("完整车架号：" + lookup.vin +
                    "\n本地扫码记录里没有这辆车。\n本次只查不填，没有新增记录。")
            } else {
                val lines = matches.take(5).map { r ->
                    fmt.format(Date(r.timeMs)) + " · " + r.source + " · " +
                        r.page.ifEmpty { "未知页面" }
                }
                val more = if (matches.size > 5)
                    "\n…等共 " + matches.size + " 次（只显示最近 5 次）" else ""
                Text("完整车架号：" + lookup.vin +
                    "\n之前扫过 " + matches.size + " 次：\n" +
                    lines.joinToString("\n") + more +
                    "\n\n本次只查不填，没有新增记录。")
            }
        },
        confirmButton = { Button(onClick = onRescan) { Text("再扫一次") } },
        dismissButton = { TextButton(onClick = onClose) { Text("关闭") } })
}

private fun writeWarehouseRecords(context: Context, records: List<WarehouseRecord>) {
    context.getSharedPreferences("workhub_records", Context.MODE_PRIVATE)
        .edit().putString("list", records.joinToString("\n") { it.raw }).apply()
}

/** 扫码记录页（1.5.19 同步 iOS 1.7.50）：上汽/鸿讯共用一份记录，
 *  搜索完整车架号/后6位/任意片段实时过滤（不区分大小写、忽略首尾空格），
 *  点记录复制完整 VIN，单条删除（搜索中按原行删不错位）、清空、导出分享。
 *  1.5.21 加「扫码查库」：扫码只查本地记录显示之前数据，不填不记。 */
@Composable
private fun WarehouseRecordsSheet(onClose: () -> Unit) {
    val context = LocalContext.current
    var records by remember { mutableStateOf(loadWarehouseRecords(context)) }
    var query by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<WarehouseRecord?>(null) }
    var lookupScanning by remember { mutableStateOf(false) }
    var lookupResult by remember { mutableStateOf<WarehouseLookup?>(null) }
    val filtered = remember(query, records) {
        val q = query.trim()
        if (q.isEmpty()) records
        else records.filter { it.vin.contains(q, ignoreCase = true) }
    }
    val dateFmt = remember { SimpleDateFormat("yyyy年M月d日 HH:mm:ss", Locale.CHINA) }
    Surface(Modifier.fillMaxSize().zIndex(6f), color = Color(0xFFF4F6FB)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    if (records.isEmpty()) return@TextButton
                    val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                    val text = records.joinToString("\n") {
                        fmt.format(Date(it.timeMs)) + "\t" + it.vin +
                            "\t后6位:" + it.vin.takeLast(6) + "\t" + it.source +
                            if (it.page.isEmpty()) "" else "\t" + it.page
                    }
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "扫码记录")
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                    context.startActivity(Intent.createChooser(send, "导出扫码记录"))
                }, enabled = records.isNotEmpty()) { Text("导出") }
                Text("扫码记录", fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                if (records.isNotEmpty()) {
                    TextButton(onClick = { confirmClear = true }) {
                        Text("清空", color = Color(0xFFD92D20))
                    }
                }
                TextButton(onClick = onClose) { Text("完成") }
            }
            OutlinedTextField(query, { query = it },
                label = { Text("搜索车架号（完整/后6位/片段）") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = if (query.isNotEmpty()) {
                    { IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "清除搜索") } }
                } else null,
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
            // 扫码查库（1.5.21）：扫码只查本地记录，有就显示之前数据，
            // 没有显示无记录；不填入、不记新记录、不自动确认。
            Button(onClick = { lookupScanning = true },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                Icon(Icons.Filled.QrCodeScanner, null)
                Spacer(Modifier.width(8.dp))
                Text("扫码查库（只查不填）")
            }
            if (records.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("还没有扫码记录。扫码成功后自动保存在本机。", color = Color.Gray)
                }
            } else if (filtered.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("没有找到包含「" + query.trim() + "」的车架号记录。", color = Color.Gray)
                }
            } else {
                LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 8.dp)) {
                    itemsIndexed(filtered, key = { index, r -> index.toString() + "|" + r.raw }) { _, record ->
                        Surface(shape = RoundedCornerShape(14.dp), color = Color.White,
                            shadowElevation = 1.dp,
                            modifier = Modifier.fillMaxWidth().clickable {
                                context.copyText(record.vin)
                                Toast.makeText(context, "已复制 " + record.vin, Toast.LENGTH_SHORT).show()
                            }) {
                            Row(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(record.vin, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                                    Text("后6位 " + record.vin.takeLast(6) + " · " + record.source +
                                        if (record.page.isEmpty()) "" else " · " + record.page,
                                        fontSize = 13.sp, color = Color.Gray)
                                    Text(dateFmt.format(Date(record.timeMs)),
                                        fontSize = 12.sp, color = Color.Gray)
                                }
                                IconButton(onClick = { pendingDelete = record }) {
                                    Icon(Icons.Filled.Delete, "删除记录", tint = Color(0xFFD92D20))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    pendingDelete?.let { target ->
        AlertDialog(onDismissRequest = { pendingDelete = null },
            title = { Text("删除记录") },
            text = { Text("确定删除这条记录吗？\n" + target.vin) },
            confirmButton = {
                Button(onClick = {
                    // 按存储原行删一条（搜索过滤后也不错位）；同毫秒同 VIN 只删一条
                    val idx = records.indexOfFirst { it.raw == target.raw }
                    if (idx >= 0) {
                        records = records.toMutableList().also { it.removeAt(idx) }
                        writeWarehouseRecords(context, records)
                    }
                    pendingDelete = null
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } })
    }
    if (confirmClear) {
        AlertDialog(onDismissRequest = { confirmClear = false },
            title = { Text("清空全部扫码记录？") },
            text = { Text("此操作不可撤销，确定要清空全部扫码记录吗？") },
            confirmButton = {
                Button(onClick = {
                    records = emptyList()
                    writeWarehouseRecords(context, records)
                    confirmClear = false
                    Toast.makeText(context, "扫码记录已清空", Toast.LENGTH_SHORT).show()
                }) { Text("清空") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } })
    }
    if (lookupScanning) {
        // 只查不填：不调用 saveWarehouseRecord、不碰网页、不自动确认
        NativeScanOverlay(onCancel = { lookupScanning = false }) { vin ->
            if (Vin.incompleteReason(vin) != null) return@NativeScanOverlay
            lookupScanning = false
            lookupResult = WarehouseLookup(vin, findWarehouseRecordsByVin(context, vin))
        }
    }
    lookupResult?.let { result ->
        WarehouseLookupDialog(result,
            onRescan = { lookupResult = null; lookupScanning = true },
            onClose = { lookupResult = null })
    }
}
