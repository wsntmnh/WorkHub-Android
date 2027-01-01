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
//（预调表扫码搜索不切电脑版：手机版内定位 A 列，内部模型/导出本地搜整行兜底，只查不改表）；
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

/** 手机版内选 A 列（1.5.24）：名称框（若有）填 A:A 回车选中整列，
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

/** 核对手机版查找落点列（1.5.24）：名称框显示当前单元格引用，列不是 A
 *  说明命中的不是车架号列，按没定位上处理继续内部模型/导出搜整行；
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

/** 1.5.24 本地搜索共用深搜（整行）：遍历页面数据模型，找含完整
 *  VIN（或后6位）的任意列单元格，并把同一行其它单元格一起带回；
 *  A 列命中排最前。只读遍历，不改数据；带节点预算和去重，防大表卡死。 */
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
  // 整行搜：任意列命中都算（1.5.24 起不再只认 A 列），
  // 结果按命中列排序，A 列命中优先显示。
  var vin6=vin.substring(vin.length-6);
  var full=[], last6=[], seen={}, scanned=0, budget=250000;
  var visited=(typeof WeakSet!=='undefined') ? new WeakSet() : null;
  function addMatch(list, row, header, rowIndex, colIndex){
    if(list.length>=16) return;
    var clean=row.filter(function(c){ return c!==''; });
    if(!clean.length) return;
    var key=colIndex+'|'+clean.join('|').substring(0,300);
    if(seen[key]) return;
    seen[key]=1;
    list.push({row:row, header:header||[], rowIndex:rowIndex,
      colIndex:colIndex||0, source:source});
  }
  function checkCell(str, row, header, rowIndex, colIndex){
    if(!str || str.length<6 || str.length>160) return;
    var norm=ydbNorm(str);
    if(norm.indexOf(vin)>=0) addMatch(full, row, header, rowIndex, colIndex);
    else if(str.length<=48 && norm.indexOf(vin6)>=0)
      addMatch(last6, row, header, rowIndex, colIndex);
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
      // 数组行：整行每一格都查，父数组首行当表头，整行带回显示
      var header=[];
      if(parentArr && indexInParent>0 && Array.isArray(parentArr[0]))
        header=ydbRowCells(parentArr[0]);
      if(node.length && !Array.isArray(node[0])){
        var rowCells=ydbRowCells(node);
        for(var ci=0;ci<node.length && ci<40;ci++){
          var cell=node[ci];
          var cellText=(typeof cell==='string') ? cell : ydbScalar(cell);
          checkCell(cellText, rowCells, header, indexInParent, ci);
        }
      }
      for(var j=0;j<node.length && scanned<=budget;j++)
        walk(node[j], depth+1, node, j, maxCol);
    }else{
      var keys=[];
      try{ keys=Object.keys(node); }catch(e){ return; }
      var effMaxCol=maxColOf(node, maxCol);
      // 单元格索引图（键=row*列数+col，腾讯内部模型常见格式）：
      // 整行每列都查，整行按同行键序拼回
      var numericKeys=keys.filter(function(k){ return /^[0-9]+$/.test(k); });
      if(effMaxCol>0 && numericKeys.length>=2
          && numericKeys.length>=keys.length*0.6){
        numericKeys.forEach(function(k){
          var idx=parseInt(k,10);
          var colIndex=idx%effMaxCol;
          var rowIndex=Math.floor(idx/effMaxCol);
          var cellText=ydbScalar(node[k]);
          if(!cellText || cellText.length<6) return;
          var row=[];
          for(var c=0;c<effMaxCol && c<40;c++){
            var v=node[String(rowIndex*effMaxCol+c)];
            row.push(ydbScalar(v).substring(0,100));
          }
          while(row.length && !row[row.length-1]) row.pop();
          checkCell(cellText, row, [], rowIndex, colIndex);
        });
      }else if(keys.length>1 && keys.length<=80){
        // 对象行：每个字段都查，整组键值带回显示，表头用键名
        var vals=[], hdrs=[];
        for(var k2=0;k2<keys.length && vals.length<40;k2++){
          vals.push(ydbScalar(node[keys[k2]]).substring(0,100));
          hdrs.push(String(keys[k2]).substring(0,30));
        }
        var isCellObj=parentArr && keys.length<=3
          && (keys.indexOf('v')>=0 || keys.indexOf('value')>=0
            || keys.indexOf('text')>=0);
        if(!isCellObj){
          for(var k3=0;k3<vals.length;k3++)
            checkCell(vals[k3], vals, hdrs, indexInParent, k3);
        }
      }
      for(var m=0;m<keys.length && scanned<=budget;m++){
        var child=node[keys[m]];
        if(child && typeof child==='object')
          walk(child, depth+1, null, -1, effMaxCol);
      }
    }
  }
  roots.forEach(function(r){ try{ walk(r, 0, null, -1, 0); }catch(e){} });
  // A 列命中优先，其余按列序；每类最多回 8 条
  full.sort(function(a,b){ return a.colIndex-b.colIndex; });
  last6.sort(function(a,b){ return a.colIndex-b.colIndex; });
  return {full:full.slice(0,8), last6:last6.slice(0,8), scanned:scanned};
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

/** 页面探查（1.5.24 手机版内）：视口宽、canvas、查找入口、内部全局对象、
 *  接口请求痕迹，只回结构信息不回表格文字。 */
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
    + ';接口请求痕迹=' + dop
    + ';内部对象=' + (model.names.join(',') || '无')
    + ';ready=' + document.readyState
    + (location.href.indexOf('login')>=0 ? ';疑似登录页' : '');
  }catch(e){ return 'error|' + (e && e.message ? e.message : e); }
})()
"""

/** 点手机版内的「查找」入口（1.5.24，不切电脑版）：找可见小元素文字/标题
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

/** 探查腾讯文档内部 JS 查找 API（1.5.24 手机版内）：枚举 SpreadsheetApp /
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

/** 本地搜索①页面数据模型深搜整行（1.5.24）：深搜 SpreadsheetApp.workbook /
 *  clientVars 等已加载数据，任意列命中回整行 JSON。只读。 */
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

/** 内部模型搜整行 + 手机版内定位 A 列（1.5.24）：直接读腾讯表格
 *  SpreadsheetApp.workbook 各工作表单元格，先 A 列完整 VIN、再整行
 *  完整 VIN、再 A 列后6位、再整行后6位；命中回整行并尝试内部选中
 *  A 列对应行（setActiveCell/selectCell/setSelection，只选中不改表）。
 *  不切电脑版、不改视口/UA、不重载。 */
private fun ydbModelSheetSearchJs(vin: String): String = """
(function(){
  try{
  $YDB_DEEP_JS
  var vin='$vin', vin6=vin.substring(vin.length-6);
  var wins=[window];
  try{
    for(var fi=0;fi<window.frames.length;fi++){
      try{ if(window.frames[fi].document) wins.push(window.frames[fi]); }catch(e){}
    }
  }catch(e){}
  var app=null;
  wins.forEach(function(w){
    try{
      if(!app && w.SpreadsheetApp && w.SpreadsheetApp.workbook
          && w.SpreadsheetApp.workbook.worksheetManager) app=w.SpreadsheetApp;
    }catch(e){}
  });
  if(!app) return JSON.stringify({full:[],last6:[],scanned:0,
    roots:'无SpreadsheetApp内部模型'});
  var wb=app.workbook, list=[];
  try{ list=wb.worksheetManager.getSheetList()||[]; }catch(e){}
  var tabId='';
  try{ tabId=new URLSearchParams(location.search).get('tab')||''; }catch(e){}
  var ordered=list.slice().sort(function(a,b){
    var ai='',bi='';
    try{ ai=String(a.getSheetId()); }catch(e){}
    try{ bi=String(b.getSheetId()); }catch(e){}
    return (bi===tabId?1:0)-(ai===tabId?1:0);
  });
  function cellText(ws,r,c){
    try{
      var cell=ws.getCellDataAtPosition(r,c);
      if(!cell) return '';
      var fmt=null;
      try{
        if(cell.formattedValue
            && typeof cell.formattedValue.value==='string')
          fmt=cell.formattedValue.value;
      }catch(e){}
      var v=(fmt!=null && fmt!=='') ? fmt : cell.value;
      if(v==null || typeof v==='object') return fmt||'';
      return String(v);
    }catch(e){ return ''; }
  }
  function headerOf(ws,rows,cols,hitRow){
    for(var r=0;r<Math.min(rows,6);r++){
      if(r===hitRow) continue;
      var cells=[],n=0;
      for(var c=0;c<cols;c++){
        var t=cellText(ws,r,c); cells.push(t.substring(0,100));
        if(t.trim()) n++;
      }
      if(n>=2) return cells;
    }
    return [];
  }
  var full=[],last6=[],scanned=0,budget=500000;
  // pass: 0=A列完整 1=整行完整 2=A列后6位 3=整行后6位
  for(var pass=0;pass<4;pass++){
    if(pass===1 && full.length) break;
    if(pass===2 && full.length) break;
    if(pass===3 && (full.length || last6.length)) break;
    var needle=(pass<2)?vin:vin6, aOnly=(pass%2===0);
    var target=(pass<2)?full:last6;
    for(var si=0;si<ordered.length && target.length<8;si++){
      var ws=ordered[si],sheetName='',rows=0,cols=0;
      try{
        sheetName=String(ws.getSheetName());
        rows=Math.min(ws.getRowCount()||0,30000);
        cols=Math.min(ws.getColCount()||0,60);
      }catch(e){ continue; }
      for(var r=0;r<rows && target.length<8;r++){
        var cEnd=aOnly?1:cols;
        for(var c=0;c<cEnd;c++){
          if(scanned>=budget) break;
          scanned++;
          var txt=cellText(ws,r,c);
          if(!txt || txt.length<6) continue;
          if(ydbNorm(txt).indexOf(needle)<0) continue;
          var rowCells=[];
          for(var cc=0;cc<cols;cc++)
            rowCells.push(cellText(ws,r,cc).substring(0,100));
          while(rowCells.length && !rowCells[rowCells.length-1])
            rowCells.pop();
          target.push({row:rowCells,header:headerOf(ws,rows,cols,r),
            rowIndex:r,colIndex:c,sheet:sheetName,source:'内部模型'});
          break; // 同一行只记一处
        }
        if(scanned>=budget) break;
      }
    }
  }
  // 命中后在手机版内定位 A 列对应行：内部选中方法，只选中不改表
  var hits=full.length?full:last6, located='';
  if(hits.length){
    var h0=hits[0],ws0=null;
    ordered.forEach(function(w){
      try{ if(String(w.getSheetName())===h0.sheet) ws0=w; }catch(e){}
    });
    var tries=[];
    try{
      if(ws0 && wb.worksheetManager.setActiveSheet)
        tries.push(['setActiveSheet',function(){
          wb.worksheetManager.setActiveSheet(ws0.getSheetId()); }]);
    }catch(e){}
    try{
      if(ws0 && wb.worksheetManager.activateSheet)
        tries.push(['activateSheet',function(){
          wb.worksheetManager.activateSheet(ws0.getSheetId()); }]);
    }catch(e){}
    try{
      if(ws0 && ws0.setActiveCell)
        tries.push(['setActiveCell',function(){
          ws0.setActiveCell(h0.rowIndex,0); }]);
    }catch(e){}
    try{
      if(ws0 && ws0.selectCell)
        tries.push(['selectCell',function(){
          ws0.selectCell(h0.rowIndex,0); }]);
    }catch(e){}
    try{
      if(ws0 && ws0.setSelection)
        tries.push(['setSelection',function(){
          ws0.setSelection(h0.rowIndex,0,h0.rowIndex,0); }]);
    }catch(e){}
    tries.forEach(function(t){
      try{ t[1](); located+=(located?',':'')+t[0]; }catch(e){}
    });
  }
  return JSON.stringify({full:full,last6:last6,scanned:scanned,
    roots:'SpreadsheetApp('+list.length+'个工作表)'
      +(located?';已内部定位A列:'+located:'')});
  }catch(e){
    return JSON.stringify({full:[],last6:[],scanned:0,
      roots:'error:'+(e && e.message ? e.message : e)});
  }
})()
"""

/** 手机版内定位到 A 列某行（1.5.24）：点工作表标签 + 内部选中
 *  A 行 + 名称框（手机版若有）填 A 行号回车。只定位不改表，
 *  不切电脑版、不改视口/UA。ref 形如 A123。 */
private fun ydbGotoColumnAJs(ref: String, sheetName: String): String {
    val safeSheet = sheetName.replace("\\", "").replace("'", "")
        .replace("\n", " ").replace("\r", " ")
    return """
(function(){
  try{
  $YDB_JS_COMMON
  var ref='$ref', sheetName='$safeSheet';
  var m=ref.match(/^A([0-9]+)$/);
  if(!m) return 'badref|'+ref;
  var rowIndex=parseInt(m[1],10)-1, done=[];
  if(sheetName){
    var bestTab=null,bestArea=1e18;
    ydbDocs().forEach(function(doc){
      try{
        var els=doc.querySelectorAll('div, span, li, a, button');
        for(var i=0;i<els.length && i<8000;i++){
          var t=(els[i].innerText||els[i].textContent||'').trim();
          if(t!==sheetName || !ydbVisible(els[i])) continue;
          var rc=els[i].getBoundingClientRect();
          var area=rc.width*rc.height;
          if(area>0 && area<bestArea){ bestArea=area; bestTab=els[i]; }
        }
      }catch(e){}
    });
    if(bestTab){ try{ bestTab.click(); done.push('切工作表'); }catch(e){} }
  }
  try{
    var app=window.SpreadsheetApp, wb=app && app.workbook;
    if(wb && wb.worksheetManager){
      var list=wb.worksheetManager.getSheetList()||[], ws0=null;
      list.forEach(function(w){
        try{
          if(!sheetName || String(w.getSheetName())===sheetName) ws0=ws0||w;
        }catch(e){}
      });
      if(ws0){
        try{
          if(wb.worksheetManager.setActiveSheet){
            wb.worksheetManager.setActiveSheet(ws0.getSheetId());
            done.push('setActiveSheet');
          }
        }catch(e){}
        try{
          if(ws0.setActiveCell){
            ws0.setActiveCell(rowIndex,0); done.push('setActiveCell');
          }
        }catch(e){}
        try{
          if(ws0.selectCell){
            ws0.selectCell(rowIndex,0); done.push('selectCell');
          }
        }catch(e){}
        try{
          if(ws0.setSelection){
            ws0.setSelection(rowIndex,0,rowIndex,0);
            done.push('setSelection');
          }
        }catch(e){}
      }
    }
  }catch(e){}
  // 名称框（手机版若有）：只认名称框形态，填 A 行号回车定位
  var cellRef=/^\$?[A-Za-z]{1,3}\$?[0-9]+(:\$?[A-Za-z]{1,3}\$?[0-9]+)?$/;
  var scored=[];
  ydbInputs().forEach(function(el){
    if((el.tagName||'').toUpperCase()!=='INPUT') return;
    if(el.disabled || el.readOnly || !ydbVisible(el)) return;
    var hint=ydbHint(el), r=el.getBoundingClientRect();
    var value=ydbInputValue(el).trim(), score=0;
    if(/名称|name-?box/.test(hint)) score+=50;
    if(cellRef.test(value)) score+=50;
    if(r.top<240) score+=15;
    if(r.width<=300) score+=10;
    if(/公式|formula|查找|搜索|find|search/.test(hint)) score-=80;
    scored.push({el:el,score:score});
  });
  scored.sort(function(a,b){ return b.score-a.score; });
  if(scored.length && scored[0].score>=50){
    ydbFill(scored[0].el, ref);
    ydbEnter(scored[0].el);
    done.push('名称框'+ref);
  }
  if(done.length) return 'located|'+done.join(',');
  return 'notlocated|手机版内无内部选中/名称框可用';
  }catch(e){ return 'error|'+(e && e.message ? e.message : e); }
})()
"""
}

/** 导出兜底（1.5.24，异步任务）：走腾讯官方导出接口拿 xlsx，
 *  在页面内解压解析、本地搜整行（A 列完整优先，再整行完整，
 *  再后6位），命中回整行。只读导出不改表；下载地址不回原生。
 *  结果放 window.__ydbLocalJob 供原生轮询。 */
private fun ydbExportSearchStartJs(vin: String): String = """
(function(){
  $YDB_DEEP_JS
  var vin='$vin', vin6=vin.substring(vin.length-6);
  var job={done:false, progress:'导出表格本地搜整行…', result:'', error:''};
  window.__ydbLocalJob=job;
  function finish(obj){ job.result=JSON.stringify(obj); job.done=true; }
  function fail(msg){
    finish({full:[],last6:[],scanned:0,
      roots:'导出失败:'+String(msg).substring(0,80)});
  }
  (async function(){
    try{
      if(location.host.indexOf('docs.qq.com')<0
          && location.host.indexOf('doc.weixin.qq.com')<0){
        fail('非腾讯文档域名'); return;
      }
      var cv=window.clientVars||{};
      var docId=cv.localPadId || cv.padId
        || location.pathname.split('/').filter(Boolean).pop();
      if(!docId){ fail('拿不到文档id'); return; }
      var sid='';
      try{
        var entries=performance.getEntriesByType('resource');
        for(var i=0;i<entries.length;i++){
          var mm=entries[i].name.match(/[?&]sid=([^&#]+)/);
          if(mm){ sid=decodeURIComponent(mm[1]); break; }
        }
      }catch(e){}
      if(!sid){
        try{ sid=new URLSearchParams(location.search).get('sid')||''; }
        catch(e){}
      }
      if(!sid){
        try{
          var ccl=cv.collab_client_vars||{};
          if(ccl.client && ccl.client.sid) sid=String(ccl.client.sid);
        }catch(e){}
      }
      var q='wedoc_xsrf=1'+(sid?'&sid='+encodeURIComponent(sid):'');
      var body=new URLSearchParams();
      body.set('docId',docId); body.set('version','2');
      body.set('captchaTicket',''); body.set('captchaRandstr','');
      var resp=await fetch('/v1/export/export_office?'+q,{
        method:'POST',credentials:'include',
        headers:{'Content-Type':'application/x-www-form-urlencoded'},
        body:body.toString()});
      var j=null;
      try{ j=await resp.json(); }catch(e){}
      if(!resp.ok || !j || j.ret!==0 || !j.operationId){
        fail('导出接口 ret='+(j&&j.ret)+' '+((j&&j.msg)||resp.status));
        return;
      }
      var fileUrl='';
      for(var p=0;p<60;p++){
        job.progress='导出表格中…('+(p+1)+')';
        await new Promise(function(res){
          setTimeout(res,p===0?600:1200); });
        var pr=await fetch('/v1/export/query_progress?operationId='
          +encodeURIComponent(j.operationId)+'&timestamp='+Date.now(),
          {credentials:'include'});
        var pj=null;
        try{ pj=await pr.json(); }catch(e){}
        if(!pr.ok || (pj && pj.ret!==undefined && pj.ret!==0)){
          fail('导出进度 ret='+(pj&&pj.ret)+' '+((pj&&pj.msg)||pr.status));
          return;
        }
        if(pj && pj.status==='Done'){ fileUrl=pj.file_url||''; break; }
        if(pj && pj.status && ['Processing','Pending','Waiting']
            .indexOf(pj.status)===-1){
          fail('导出状态 '+pj.status); return;
        }
      }
      if(!fileUrl){ fail('导出超时或没给文件'); return; }
      job.progress='解析导出表格搜整行…';
      var fr=await fetch(fileUrl,{credentials:'include'});
      if(!fr.ok){ fail('下载导出文件 HTTP '+fr.status); return; }
      var buf=await fr.arrayBuffer();
      if(buf.byteLength>40*1024*1024){ fail('导出文件太大'); return; }
      var dv=new DataView(buf), u8=new Uint8Array(buf), eocd=-1;
      for(var s=buf.byteLength-22;
          s>=Math.max(0,buf.byteLength-65558);s--){
        if(dv.getUint32(s,true)===0x06054b50){ eocd=s; break; }
      }
      if(eocd<0){ fail('导出文件不是xlsx'); return; }
      var count=dv.getUint16(eocd+10,true);
      var cdOff=dv.getUint32(eocd+16,true);
      var files={},pos=cdOff;
      for(var ci=0;ci<count;ci++){
        if(dv.getUint32(pos,true)!==0x02014b50) break;
        var method=dv.getUint16(pos+10,true);
        var compSize=dv.getUint32(pos+20,true);
        var nameLen=dv.getUint16(pos+28,true);
        var extraLen=dv.getUint16(pos+30,true);
        var commentLen=dv.getUint16(pos+32,true);
        var localOff=dv.getUint32(pos+42,true);
        var name=new TextDecoder().decode(
          u8.subarray(pos+46,pos+46+nameLen));
        files[name]={method:method,compSize:compSize,localOff:localOff};
        pos+=46+nameLen+extraLen+commentLen;
      }
      async function readText(name){
        var f=files[name];
        if(!f) return '';
        var lnLen=dv.getUint16(f.localOff+26,true);
        var leLen=dv.getUint16(f.localOff+28,true);
        var start=f.localOff+30+lnLen+leLen;
        var comp=u8.subarray(start,start+f.compSize);
        if(f.method===0) return new TextDecoder().decode(comp);
        if(typeof DecompressionStream==='undefined')
          throw new Error('系统不支持解压导出文件');
        var stream=new Blob([comp]).stream()
          .pipeThrough(new DecompressionStream('deflate-raw'));
        return await new Response(stream).text();
      }
      function parseXml(text){
        return new DOMParser().parseFromString(text,'text/xml');
      }
      var shared=[];
      var ssText=await readText('xl/sharedStrings.xml');
      if(ssText){
        var sis=parseXml(ssText).getElementsByTagName('si');
        for(var a=0;a<sis.length;a++){
          var ts=sis[a].getElementsByTagName('t'),joined='';
          for(var b=0;b<ts.length;b++) joined+=ts[b].textContent||'';
          shared.push(joined);
        }
      }
      var wbText=await readText('xl/workbook.xml');
      var relsText=await readText('xl/_rels/workbook.xml.rels');
      var relMap={};
      if(relsText){
        var rels=parseXml(relsText).getElementsByTagName('Relationship');
        for(var rI=0;rI<rels.length;rI++){
          var target=rels[rI].getAttribute('Target')||'';
          if(target.charAt(0)==='/') target=target.slice(1);
          else if(target.indexOf('xl/')!==0) target='xl/'+target;
          relMap[rels[rI].getAttribute('Id')]=target;
        }
      }
      var sheetDefs=[];
      if(wbText){
        var shEls=parseXml(wbText).getElementsByTagName('sheet');
        for(var sI=0;sI<shEls.length;sI++){
          var rid='',attrs=shEls[sI].attributes;
          for(var aI=0;aI<attrs.length;aI++)
            if(attrs[aI].localName==='id') rid=attrs[aI].value;
          sheetDefs.push({
            name:shEls[sI].getAttribute('name')||('工作表'+(sI+1)),
            path:relMap[rid]||('xl/worksheets/sheet'+(sI+1)+'.xml')});
        }
      }
      if(!sheetDefs.length){
        Object.keys(files).forEach(function(nm){
          if(/^xl\/worksheets\/sheet\d+\.xml$/.test(nm))
            sheetDefs.push({name:nm,path:nm});
        });
      }
      var allSheets=[];
      for(var dI=0;dI<sheetDefs.length;dI++){
        var xml=await readText(sheetDefs[dI].path);
        if(!xml) continue;
        var doc=parseXml(xml);
        var rowEls=doc.getElementsByTagName('row');
        var rowsMap={},maxRow=-1;
        for(var rJ=0;rJ<rowEls.length;rJ++){
          var rNum=parseInt(rowEls[rJ].getAttribute('r')||'0',10)-1;
          if(rNum<0) rNum=rJ;
          var cells=[];
          var cEls=rowEls[rJ].getElementsByTagName('c');
          for(var cJ=0;cJ<cEls.length;cJ++){
            var refAttr=cEls[cJ].getAttribute('r')||'';
            var colM=refAttr.match(/^([A-Z]+)/),col=cJ;
            if(colM){
              col=0;
              for(var k=0;k<colM[1].length;k++)
                col=col*26+(colM[1].charCodeAt(k)-64);
              col-=1;
            }
            var tAttr=cEls[cJ].getAttribute('t')||'',val='';
            if(tAttr==='inlineStr'){
              var its=cEls[cJ].getElementsByTagName('t');
              for(var tJ=0;tJ<its.length;tJ++)
                val+=its[tJ].textContent||'';
            }else{
              var vEls=cEls[cJ].getElementsByTagName('v');
              var raw=vEls.length?(vEls[0].textContent||''):'';
              val=tAttr==='s'?(shared[parseInt(raw,10)]||''):raw;
            }
            cells[col]=val;
          }
          rowsMap[rNum]=cells;
          if(rNum>maxRow) maxRow=rNum;
        }
        var rowsArr=[];
        for(var rr=0;rr<=maxRow;rr++) rowsArr.push(rowsMap[rr]||[]);
        allSheets.push({name:sheetDefs[dI].name,rows:rowsArr});
      }
      function headerOf(rows,hitRow){
        for(var r=0;r<Math.min(rows.length,6);r++){
          if(r===hitRow) continue;
          var cells=rows[r]||[],n=0;
          for(var c=0;c<cells.length;c++)
            if(cells[c]!=null && String(cells[c]).trim()!=='') n++;
          if(n>=2)
            return cells.map(function(v){
              return String(v==null?'':v).substring(0,100); });
        }
        return [];
      }
      var full=[],last6=[],scanned=0;
      // pass: 0=A列完整 1=整行完整 2=A列后6位 3=整行后6位
      for(var pass=0;pass<4;pass++){
        if(pass===1 && full.length) break;
        if(pass===2 && full.length) break;
        if(pass===3 && (full.length || last6.length)) break;
        var needle=(pass<2)?vin:vin6,aOnly=(pass%2===0);
        var target=(pass<2)?full:last6;
        allSheets.forEach(function(sh){
          sh.rows.forEach(function(cells,rIdx){
            if(target.length>=8) return;
            var cEnd=aOnly?1:Math.min(cells.length,40);
            for(var cIdx=0;cIdx<cEnd;cIdx++){
              scanned++;
              var v=cells[cIdx];
              if(v && ydbNorm(v).indexOf(needle)>=0){
                var rowCells=cells.slice(0,40).map(function(x){
                  return String(x==null?'':x).substring(0,100); });
                while(rowCells.length
                    && !rowCells[rowCells.length-1]) rowCells.pop();
                target.push({row:rowCells,
                  header:headerOf(sh.rows,rIdx),rowIndex:rIdx,
                  colIndex:cIdx,sheet:sh.name,source:'导出表格'});
                break;
              }
            }
          });
        });
      }
      finish({full:full,last6:last6,scanned:scanned,
        roots:'官方导出xlsx('+allSheets.length+'个工作表)本地搜整行'});
    }catch(e){
      fail(e && e.message ? e.message : e);
    }
  })();
  return 'started';
})()
"""

/** 轮询导出取数任务：未完成回 progress，完成回结果 JSON。 */
private const val YDB_EXPORT_POLL_JS = """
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
            val colIndex = m.optInt("colIndex", 0)
            val sheet = m.optString("sheet")
            val source = m.optString("source")
            sb.append("\n—— 第 ").append(i + 1).append(" 条")
            if (sheet.isNotEmpty()) sb.append("（工作表「").append(sheet).append("」")
            else sb.append("（")
            if (rowIndex >= 0) sb.append("第 ").append(rowIndex + 1).append(" 行")
            sb.append("，命中 ").append(ydbColLetter(colIndex)).append(" 列")
            if (source.isNotEmpty()) sb.append(" · ").append(source)
            sb.append("）")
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

/** 本地搜整行第一条命中的行号与工作表名（手机版内定位 A 列行用）。 */
private fun ydbFirstHit(json: String): Pair<Int, String>? {
    return try {
        val obj = org.json.JSONObject(json)
        val full = obj.optJSONArray("full")
        val arr = if (full != null && full.length() > 0) full
            else obj.optJSONArray("last6")
        val m = arr?.optJSONObject(0) ?: return null
        Pair(m.optInt("rowIndex", -1), m.optString("sheet"))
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

/** A 列筛选面板状态（1.5.24）：手机版内可见搜索框且所在容器
 *  含「筛选/排序」，或有「筛选排序/按值筛选」标题，即面板已打开。 */
private const val YDB_FILTER_STATE_JS = """
(function(){
  try{
  $YDB_JS_COMMON
  var titles=0;
  ydbDocs().forEach(function(doc){
    try{
      var els=doc.querySelectorAll('div, span, p, button');
      for(var i=0;i<els.length;i++){
        var t=(els[i].textContent||'').trim();
        if((t==='筛选排序' || t==='筛选' || t==='按值筛选'
            || t==='排序和筛选') && ydbVisible(els[i])){
          var r=els[i].getBoundingClientRect();
          if(r.width>0 && r.width<320 && r.height>0 && r.height<90)
            titles++;
        }
      }
    }catch(e){}
  });
  var searchBox=null;
  ydbInputs().forEach(function(el){
    if(searchBox || !ydbVisible(el) || el.disabled) return;
    var hint=ydbHint(el);
    if(!/搜索|search/.test(hint)) return;
    var cur=el;
    for(var up=0;up<7 && cur;up++){
      var txt=(cur.textContent||'');
      var r=cur.getBoundingClientRect ? cur.getBoundingClientRect() : null;
      if(r && r.width>0 && txt.length<4000
          && /筛选|排序/.test(txt)){ searchBox=el; break; }
      cur=cur.parentElement;
    }
  });
  if(searchBox) return 'open|搜索框'+ydbDesc(searchBox)+';标题'+titles;
  if(titles>0) return 'open|筛选标题'+titles+';搜索框未定位';
  return 'closed|筛选面板未打开';
  }catch(e){ return 'error|'+(e && e.message ? e.message : e); }
})()
"""

/** 打开 A 列筛选面板（1.5.24，手机版内，不切电脑版）：依次试
 *  ①DOM 里 A 列区域的筛选图标/按钮 ②内部 JS 筛选 API 白名单
 *  show/open 方法（传列号 0）③点 A 列列头。只打开面板不改表。 */
private const val YDB_OPEN_FILTER_JS = """
(function(){
  try{
  $YDB_JS_COMMON
  // ① DOM 筛选图标：提示/类名含筛选/filter，位于左侧 A 列区域上方
  var best=null,bestArea=1e18;
  ydbDocs().forEach(function(doc){
    try{
      var vw=doc.defaultView.innerWidth||0, vh=doc.defaultView.innerHeight||0;
      var els=doc.querySelectorAll(
        'button, a, div, span, i, svg, [role="button"]');
      for(var i=0;i<els.length;i++){
        var el=els[i];
        var label=((el.getAttribute && (el.getAttribute('aria-label')
          || el.getAttribute('title'))) || '');
        var hint=(label+' '+ydbHint(el)).toLowerCase();
        if(!/筛选|filter/.test(hint)) continue;
        if(/清除|取消|关闭|clear|cancel|close/.test(hint)) continue;
        if(!ydbVisible(el)) continue;
        var r=el.getBoundingClientRect();
        if(r.width<=0 || r.width>200 || r.height<=0 || r.height>90)
          continue;
        if(r.left>vw*0.55 || r.top>vh*0.6) continue;
        var area=r.width*r.height;
        if(area<bestArea){ bestArea=area; best=el; }
      }
    }catch(e){}
  });
  if(best){
    try{ best.click(); }catch(e){
      ['pointerdown','mousedown','pointerup','mouseup','click']
        .forEach(function(type){
          try{ best.dispatchEvent(new MouseEvent(type,
            {bubbles:true,cancelable:true})); }catch(e2){}
        });
    }
    return 'clicked|DOM筛选图标'+ydbDesc(best);
  }
  // ② 内部 JS 筛选 API：只调 show/open 类方法，传 A 列号 0
  var roots=[];
  function addRoot(name,obj){
    if(obj && (typeof obj==='object' || typeof obj==='function'))
      roots.push({name:name,obj:obj});
  }
  try{ addRoot('SpreadsheetApp',window.SpreadsheetApp); }catch(e){}
  try{
    var wb=window.SpreadsheetApp && window.SpreadsheetApp.workbook;
    addRoot('workbook',wb);
    if(wb){
      addRoot('worksheetManager',wb.worksheetManager);
      var ws=null;
      try{
        var list=wb.worksheetManager
          && wb.worksheetManager.getSheetList();
        if(list && list.length) ws=list[0];
      }catch(e){}
      try{ if(!ws && wb.getActiveSheet) ws=wb.getActiveSheet(); }
      catch(e){}
      addRoot('activeSheet',ws);
      try{ if(ws && ws.setActiveCell) ws.setActiveCell(0,0); }catch(e){}
    }
  }catch(e){}
  var called=[];
  roots.forEach(function(root){
    var cur=root.obj,depth=0,seen={};
    while(cur && depth<3){
      var keys=[];
      try{ keys=Object.getOwnPropertyNames(cur); }catch(e){}
      keys.forEach(function(k){
        if(seen[k]) return;
        seen[k]=1;
        if(!/filter/i.test(k)) return;
        var v=null;
        try{ v=root.obj[k]; }catch(e){}
        if(typeof v==='function' && /^(show|open)/i.test(k)
            && called.length<4){
          try{ v.call(root.obj,0); called.push(root.name+'.'+k+'(0)'); }
          catch(e){
            try{ v.call(root.obj); called.push(root.name+'.'+k+'()'); }
            catch(e2){}
          }
        }else if(v && typeof v==='object'){
          ['show','open','showPanel','openPanel','showFilter',
           'openFilter'].forEach(function(m){
            if(typeof v[m]==='function' && called.length<4){
              try{ v[m](0); called.push(root.name+'.'+k+'.'+m+'(0)'); }
              catch(e){
                try{ v[m](); called.push(root.name+'.'+k+'.'+m+'()'); }
                catch(e2){}
              }
            }
          });
        }
      });
      try{ cur=Object.getPrototypeOf(cur); }catch(e){ cur=null; }
      depth++;
    }
  });
  if(called.length) return 'clicked|内部筛选API:'+called.join(',');
  // ③ 点 A 列列头（文字正好是 A 的小元素，靠左靠上）
  var head=null,headArea=1e18;
  ydbDocs().forEach(function(doc){
    try{
      var vw=doc.defaultView.innerWidth||0;
      var els=doc.querySelectorAll('div, span, th, td');
      for(var i=0;i<els.length;i++){
        var el=els[i];
        if((el.textContent||'').trim()!=='A') continue;
        if(!ydbVisible(el)) continue;
        var r=el.getBoundingClientRect();
        if(r.width<16 || r.width>320 || r.height<12 || r.height>70)
          continue;
        if(r.left>vw*0.4 || r.top>320) continue;
        var area=r.width*r.height;
        if(area<headArea){ headArea=area; head=el; }
      }
    }catch(e){}
  });
  if(head){
    try{ head.click(); }catch(e){}
    return 'clicked|A列列头'+ydbDesc(head);
  }
  return 'notfound|DOM筛选图标/内部API/A列列头都没找到';
  }catch(e){ return 'error|'+(e && e.message ? e.message : e); }
})()
"""

/** 点筛选菜单项（1.5.24）：点 A 列头后若弹出菜单，点其中
 *  「筛选/筛选排序/创建筛选」小元素打开面板。 */
private const val YDB_CLICK_FILTER_MENU_JS = """
(function(){
  try{
  $YDB_JS_COMMON
  var best=null,bestArea=1e18;
  ydbDocs().forEach(function(doc){
    try{
      var els=doc.querySelectorAll('button, a, div, span, li, [role="menuitem"]');
      for(var i=0;i<els.length;i++){
        var el=els[i];
        var t=(el.textContent||'').trim();
        if(t!=='筛选' && t!=='筛选排序' && t!=='创建筛选'
            && t!=='排序和筛选' && t!=='按值筛选') continue;
        if(!ydbVisible(el)) continue;
        var r=el.getBoundingClientRect();
        if(r.width<=0 || r.width>340 || r.height<=0 || r.height>90)
          continue;
        var area=r.width*r.height;
        if(area<bestArea){ bestArea=area; best=el; }
      }
    }catch(e){}
  });
  if(!best) return 'noentry|没找到筛选菜单项';
  try{ best.click(); }catch(e){
    ['pointerdown','mousedown','pointerup','mouseup','click']
      .forEach(function(type){
        try{ best.dispatchEvent(new MouseEvent(type,
          {bubbles:true,cancelable:true})); }catch(e2){}
      });
  }
  return 'clicked|筛选菜单'+ydbDesc(best);
  }catch(e){ return 'error|'+(e && e.message ? e.message : e); }
})()
"""

/** canvas 上点 A 列筛选图标位置（1.5.24，最后手段）：按内部模型
 *  A 列宽估算图标在 A 列头右端，派发触摸/指针/鼠标事件。
 *  只点这一处，不改表。 */
private const val YDB_TAP_FILTER_CANVAS_JS = """
(function(){
  try{
  $YDB_JS_COMMON
  var big=null,bigArea=0;
  ydbDocs().forEach(function(doc){
    try{
      var cs=doc.querySelectorAll('canvas');
      for(var i=0;i<cs.length;i++){
        var r=cs[i].getBoundingClientRect();
        if(r.width*r.height>bigArea){ bigArea=r.width*r.height; big=cs[i]; }
      }
    }catch(e){}
  });
  if(!big) return 'nocanvas|没有canvas';
  var rect=big.getBoundingClientRect();
  var colW=0;
  try{
    var wb=window.SpreadsheetApp && window.SpreadsheetApp.workbook;
    var list=wb && wb.worksheetManager
      && wb.worksheetManager.getSheetList();
    var ws=list && list[0];
    if(ws){
      ['getColWidth','getColumnWidth','getColWidths'].forEach(function(m){
        if(!colW && typeof ws[m]==='function'){
          try{
            var v=ws[m](0);
            if(typeof v==='number' && v>30 && v<600) colW=v;
          }catch(e){}
        }
      });
    }
  }catch(e){}
  // 行号栏约 36，A 列宽取模型值或估 150；图标在 A 列头右端内侧，
  // 纵向在列字母头（约 26）下方第一行中间
  var x=rect.left+36+(colW||150)-14;
  var y=rect.top+26+16;
  if(x>rect.left+rect.width*0.6) x=rect.left+rect.width*0.38;
  var win=big.ownerDocument.defaultView;
  ['pointerdown','touchstart','mousedown','pointerup','touchend',
   'mouseup','click'].forEach(function(type){
    try{
      var ev;
      if(type.indexOf('pointer')===0 && win.PointerEvent)
        ev=new win.PointerEvent(type,{bubbles:true,cancelable:true,
          clientX:x,clientY:y,pointerId:1,pointerType:'touch'});
      else if(type.indexOf('touch')===0 && win.TouchEvent
          && win.Touch){
        var touch=new win.Touch({identifier:1,target:big,
          clientX:x,clientY:y});
        ev=new win.TouchEvent(type,{bubbles:true,cancelable:true,
          touches:type==='touchend'?[]:[touch],
          changedTouches:[touch]});
      }else
        ev=new win.MouseEvent(type,{bubbles:true,cancelable:true,
          clientX:x,clientY:y});
      big.dispatchEvent(ev);
    }catch(e){}
  });
  return 'tapped|canvas A列筛选位 x='+Math.round(x)+' y='+Math.round(y)
    +';A列宽='+(colW||'估150');
  }catch(e){ return 'error|'+(e && e.message ? e.message : e); }
})()
"""

/** 筛选面板搜索框填 VIN 并触发搜索（1.5.24）：只认筛选面板内
 *  搜索框（提示含搜索且容器含筛选/排序），真实填值 + input/
 *  change/keyup + 回车，让面板按 VIN 筛选值列表。 */
private fun ydbFillFilterSearchJs(vin: String): String = """
(function(){
  try{
  $YDB_JS_COMMON
  var vin='$vin';
  var scored=[];
  ydbInputs().forEach(function(el){
    var tag=(el.tagName||'').toUpperCase();
    var type=((el.getAttribute && el.getAttribute('type'))||'')
      .toLowerCase();
    if(tag==='INPUT' && ['password','hidden','checkbox','radio',
        'file','button','submit'].indexOf(type)>=0) return;
    if(el.disabled || el.readOnly || !ydbVisible(el)) return;
    var hint=ydbHint(el);
    var score=0;
    if(/搜索|search/.test(hint)) score+=50;
    if(type==='search') score+=20;
    var cur=el,inPanel=false;
    for(var up=0;up<7 && cur;up++){
      var txt=(cur.textContent||'');
      var r=cur.getBoundingClientRect
        ? cur.getBoundingClientRect() : null;
      if(r && r.width>0 && txt.length<4000
          && /筛选|排序/.test(txt)){ inPanel=true; break; }
      cur=cur.parentElement;
    }
    if(inPanel) score+=50;
    if(/名称|name-?box|公式|formula|车架|vin/.test(hint)) score-=70;
    scored.push({el:el,score:score});
  });
  scored.sort(function(a,b){ return b.score-a.score; });
  if(!scored.length || scored[0].score<80)
    return 'noinput|筛选面板搜索框没定位到，最高分='
      +(scored.length?scored[0].score:'无');
  var el=scored[0].el;
  var r=el.getBoundingClientRect();
  window.__ydbFilterSearchRect={left:r.left,top:r.top,
    width:r.width,height:r.height};
  ydbFill(el,vin);
  ['keyup','change'].forEach(function(type){
    try{ el.dispatchEvent(new Event(type,{bubbles:true})); }catch(e){}
  });
  ydbEnter(el);
  return 'filled|筛选搜索框'+ydbDesc(el)+':'+scored[0].score;
  }catch(e){ return 'error|'+(e && e.message ? e.message : e); }
})()
"""

/** 筛选搜索后应用（1.5.24）：值列表里找含完整 VIN 的小行，
 *  未选中就点它（或其复选框），再点面板内「确定/应用」应用
 *  筛选；没找到匹配行不点确定，免得应用错筛选。 */
private fun ydbApplyFilterSearchJs(vin: String): String = """
(function(){
  try{
  $YDB_JS_COMMON
  var vin='$vin';
  var best=null,bestArea=1e18;
  ydbDocs().forEach(function(doc){
    try{
      var els=doc.querySelectorAll('div, span, li, label, td');
      for(var i=0;i<els.length;i++){
        var el=els[i];
        var t=(el.textContent||'').trim().toUpperCase();
        if(t.indexOf(vin)<0 || t.length>60) continue;
        if(!ydbVisible(el)) continue;
        var r=el.getBoundingClientRect();
        if(r.width<=0 || r.width>520 || r.height<=0 || r.height>90)
          continue;
        var area=r.width*r.height;
        if(area<bestArea){ bestArea=area; best=el; }
      }
    }catch(e){}
  });
  if(!best) return 'nomatch|筛选值列表里没找到完整车架号行';
  var row=best;
  for(var up=0;up<4 && row.parentElement;up++){
    var pr=row.parentElement.getBoundingClientRect();
    if(pr.height>0 && pr.height<=90 && pr.width<=560)
      row=row.parentElement;
    else break;
  }
  var checked=false;
  try{
    var cls=String(row.className||'')+' '+String(best.className||'');
    if(/checked|selected|active/.test(cls)) checked=true;
    if(row.getAttribute && row.getAttribute('aria-checked')==='true')
      checked=true;
    var cb=row.querySelector
      && row.querySelector('input[type="checkbox"]');
    if(cb && cb.checked) checked=true;
    if(!checked){
      if(cb) cb.click();
      else row.click();
    }
  }catch(e){}
  return 'listed|已选筛选值行'+ydbDesc(row)
    +(checked?'(原本已选)':'(已点选)');
  }catch(e){ return 'error|'+(e && e.message ? e.message : e); }
})()
"""

/** 点筛选面板「确定/应用」（1.5.24）：只点筛选面板容器内
 *  文字正好是确定/应用/完成的小按钮。 */
private const val YDB_CONFIRM_FILTER_JS = """
(function(){
  try{
  $YDB_JS_COMMON
  var best=null,bestArea=1e18;
  ydbDocs().forEach(function(doc){
    try{
      var els=doc.querySelectorAll('button, a, div, span');
      for(var i=0;i<els.length;i++){
        var el=els[i];
        var t=(el.textContent||'').trim();
        if(t!=='确定' && t!=='应用' && t!=='完成') continue;
        if(!ydbVisible(el)) continue;
        var r=el.getBoundingClientRect();
        if(r.width<=0 || r.width>260 || r.height<=0 || r.height>90)
          continue;
        var cur=el,inPanel=false;
        for(var up=0;up<7 && cur;up++){
          var txt=(cur.textContent||'');
          if(txt.length<4000 && /筛选|排序|清除/.test(txt)){
            inPanel=true; break;
          }
          cur=cur.parentElement;
        }
        if(!inPanel) continue;
        var area=r.width*r.height;
        if(area<bestArea){ bestArea=area; best=el; }
      }
    }catch(e){}
  });
  if(!best) return 'noconfirm|筛选面板里没找到确定/应用按钮';
  try{ best.click(); }catch(e){
    ['pointerdown','mousedown','pointerup','mouseup','click']
      .forEach(function(type){
        try{ best.dispatchEvent(new MouseEvent(type,
          {bubbles:true,cancelable:true})); }catch(e2){}
      });
  }
  return 'confirmed|已点筛选确定'+ydbDesc(best);
  }catch(e){ return 'error|'+(e && e.message ? e.message : e); }
})()
"""

/** 荣威预调表：腾讯文档，应用内微信扫码登录不跳微信，手动粘贴。
 *  1.5.24 扫码搜索改手机版内搜索（Ws：不要打开电脑版）：
 *  全程不切电脑版、不改视口、不换 UA、不重载，页面保持手机版。
 *  流程顺序（Ws 定）：点扫码搜索 → 先打开 A 列筛选面板 →
 *  再出扫描界面 → 扫描结果自动填回筛选面板搜索框并触发搜索
 *  （选匹配值 + 点确定应用筛选）。面板没打开/搜索框没填上时
 *  才走兜底依次：①DOM 查找（只认左侧 A 列区域）②手机版内查找：
 *  名称框（若有）选 A:A → 点手机版查找入口/内部 JS 查找 API/
 *  合成 Ctrl+F 填完整 VIN 回车，核对计数与落点列=A
 *  ③内部模型：SpreadsheetApp 各工作表先 A 列、再整行搜完整
 *  VIN（后6位兜底），命中内部选中定位 A 列对应行 + 弹整行
 *  ④页面数据深搜整行 ⑤官方导出 xlsx 本地搜整行兜底，命中
 *  在手机版内定位 A 列对应行 + 弹整行。只查不改表；全失败弹
 *  简洁诊断并复制 VIN。初始登录 UA 不变（应用内扫码登录用），
 *  搜索过程不再打开电脑版布局。 */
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
    var filterNote by remember { mutableStateOf("") }

    // 点扫码搜索：先打开 A 列筛选面板，再出扫描界面（Ws 流程顺序）。
    // 面板打开失败也照常扫码，扫完走手机版内查找/模型/导出兜底。
    fun startScanSearch() {
        if (searching || scanning) return
        searching = true
        searchStage = "打开A列筛选…"
        scope.launch {
            val notes = mutableListOf<String>()
            try {
                var state = evalJsForResult(webView, YDB_FILTER_STATE_JS)
                notes.add("筛选面板状态: $state")
                if (!state.startsWith("open|")) {
                    val open = evalJsForResult(webView, YDB_OPEN_FILTER_JS)
                    notes.add("打开A列筛选: $open")
                    delay(900)
                    state = evalJsForResult(webView, YDB_FILTER_STATE_JS)
                    notes.add("打开后状态: $state")
                }
                if (!state.startsWith("open|")) {
                    val menu = evalJsForResult(
                        webView, YDB_CLICK_FILTER_MENU_JS)
                    notes.add("筛选菜单: $menu")
                    if (menu.startsWith("clicked|")) {
                        delay(900)
                        state = evalJsForResult(
                            webView, YDB_FILTER_STATE_JS)
                        notes.add("菜单后状态: $state")
                    }
                }
                if (!state.startsWith("open|")) {
                    val tap = evalJsForResult(
                        webView, YDB_TAP_FILTER_CANVAS_JS)
                    notes.add("canvas点A列筛选: $tap")
                    delay(900)
                    state = evalJsForResult(webView, YDB_FILTER_STATE_JS)
                    notes.add("canvas后状态: $state")
                    if (!state.startsWith("open|")) {
                        val menu2 = evalJsForResult(
                            webView, YDB_CLICK_FILTER_MENU_JS)
                        notes.add("筛选菜单2: $menu2")
                        if (menu2.startsWith("clicked|")) {
                            delay(900)
                            state = evalJsForResult(
                                webView, YDB_FILTER_STATE_JS)
                            notes.add("菜单2后状态: $state")
                        }
                    }
                }
                filterNote = notes.joinToString("\n")
                if (!state.startsWith("open|")) {
                    Toast.makeText(context,
                        "A列筛选面板没打开，先扫码再手机版内查找",
                        Toast.LENGTH_SHORT).show()
                }
            } finally {
                searching = false
                searchStage = ""
                scanning = true
            }
        }
    }

    fun runSearch(vin: String) {
        if (searching) return
        searching = true
        scope.launch {
            val log = mutableListOf<String>()
            if (filterNote.isNotEmpty()) log.add(filterNote)
            // 本地搜整行命中：先在手机版内定位 A 列对应行，再弹整行
            suspend fun showLocalResult(json: String, label: String): Boolean {
                val result = formatYdbLocalResult(json, vin) ?: return false
                var body = result.second
                val hit = ydbFirstHit(json)
                if (hit != null && hit.first >= 0) {
                    val ref = "A" + (hit.first + 1)
                    val goto = evalJsForResult(
                        webView, ydbGotoColumnAJs(ref, hit.second))
                    log.add("$label 手机版定位$ref: $goto")
                    body += if (goto.startsWith("located|"))
                        "\n已在手机版定位到 $ref，关掉弹窗可看。"
                    else "\n手机版内定位没确认到，以上整行信息为准。"
                }
                resultDialog = Pair(result.first, body)
                return true
            }
            // 扫描结果自动输入 A 列筛选面板搜索框并触发搜索：
            // 面板不在就先重开一次；填上后选匹配值行 + 点确定应用。
            // 回 true 表示已在筛选面板完成搜索，不再走兜底。
            suspend fun tryFilterSearch(
                vin: String, log: MutableList<String>): Boolean {
                searchStage = "填入筛选搜索框…"
                var state = evalJsForResult(webView, YDB_FILTER_STATE_JS)
                log.add("⓪ 筛选面板状态: $state")
                if (!state.startsWith("open|")) {
                    val open = evalJsForResult(webView, YDB_OPEN_FILTER_JS)
                    log.add("⓪ 重开A列筛选: $open")
                    delay(900)
                    state = evalJsForResult(webView, YDB_FILTER_STATE_JS)
                    log.add("⓪ 重开后状态: $state")
                }
                if (!state.startsWith("open|")) return false
                val fill = evalJsForResult(
                    webView, ydbFillFilterSearchJs(vin))
                log.add("⓪ 筛选搜索框填入: $fill")
                if (!fill.startsWith("filled|")) return false
                delay(1000)
                var apply = evalJsForResult(
                    webView, ydbApplyFilterSearchJs(vin))
                log.add("⓪ 筛选值行: $apply")
                if (!apply.startsWith("listed|")) {
                    delay(1000)
                    apply = evalJsForResult(
                        webView, ydbApplyFilterSearchJs(vin))
                    log.add("⓪ 筛选值行(重试): $apply")
                }
                if (!apply.startsWith("listed|")) {
                    // 已填入搜索框但值列表没匹配行：不点确定，
                    // 继续内部模型/导出搜整行兜底
                    log.add("⓪ 筛选搜索已填入但无匹配行，继续兜底")
                    return false
                }
                delay(500)
                val confirm = evalJsForResult(
                    webView, YDB_CONFIRM_FILTER_JS)
                log.add("⓪ 筛选确定: $confirm")
                Toast.makeText(context,
                    if (confirm.startsWith("confirmed|"))
                        "已按车架号筛选A列"
                    else "已在A列筛选搜索车架号",
                    Toast.LENGTH_SHORT).show()
                return true
            }
            // 手机版内查找一轮（不切电脑版）：选 A 列 → 查找入口/
            // 内部 API/Ctrl+F → 填 VIN → 核对计数与落点列
            // 回 found（A 列定位）/ unknown（查找框已填入看结果）/
            // notfound（明确未找到或落点不在 A 列）/ noinput（没打开）
            suspend fun tryMobileFind(): String {
                searchStage = "手机版查找A列…"
                val selectA = evalJsForResult(webView, ydbSelectColumnAJs())
                log.add("② 手机版选A列: $selectA")
                if (selectA.startsWith("selected|")) delay(500)
                var fillFind = ""
                val entry = evalJsForResult(webView, ydbClickFindEntryJs())
                log.add("② 手机版查找入口: $entry")
                if (entry.startsWith("clicked|")) {
                    delay(700)
                    fillFind = evalJsForResult(webView, ydbFillFindBoxJs(vin))
                    log.add("② 查找框填入: $fillFind")
                }
                if (!fillFind.startsWith("filled|")) {
                    val internal = evalJsForResult(
                        webView, ydbInternalFindJs(vin))
                    log.add("② 内部JS查找API: $internal")
                    if (internal.contains("已调用=") &&
                        !internal.contains("已调用=无")) {
                        delay(800)
                        fillFind = evalJsForResult(
                            webView, ydbFillFindBoxJs(vin))
                        log.add("② 查找框填入(内部API后): $fillFind")
                    }
                }
                if (!fillFind.startsWith("filled|")) {
                    val ctrlF = evalJsForResult(webView, ydbCtrlFJs())
                    log.add("② Ctrl+F: $ctrlF")
                    delay(700)
                    fillFind = evalJsForResult(webView, ydbFillFindBoxJs(vin))
                    log.add("② 查找框填入(Ctrl+F后): $fillFind")
                }
                if (!fillFind.startsWith("filled|")) return "noinput"
                delay(900)
                val verify = evalJsForResult(webView, ydbVerifyFindJs(vin))
                log.add("② 查找核对: $verify")
                if (verify.startsWith("found|")) {
                    val col = evalJsForResult(webView, ydbVerifyColumnAJs())
                    log.add("② 落点列核对: $col")
                    // 落点不在 A 列：命中的不是车架号列，继续搜整行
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
                    log.add("探查(手机版): $probe0")
                    if (probe0.contains("疑似登录页")) {
                        log.add("先在预调表登录并打开表格再扫码搜索")
                    } else if (tryFilterSearch(vin, log)) {
                        // 筛选面板搜索框已填 VIN 并触发搜索筛选
                        return@launch
                    } else {
                        // ① DOM 查找，只认左侧 A 列区域
                        searchStage = "手机版A列查找…"
                        val dom = evalJsForResult(webView, ydbDomFindJs(vin))
                        log.add("① DOM查找(A列区): $dom")
                        if (dom.startsWith("found|")) {
                            Toast.makeText(context, "已在手机版A列定位",
                                Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                        // ② 手机版内查找（不打开电脑版）
                        val findResult = tryMobileFind()
                        if (findResult == "found") {
                            Toast.makeText(context, "已在手机版A列定位",
                                Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                        // ③ 内部模型搜整行（A 列优先），命中定位 A 列行
                        searchStage = "内部模型搜整行…"
                        val sheetJson = evalJsForResult(
                            webView, ydbModelSheetSearchJs(vin))
                        log.add("③ 内部模型搜整行: " +
                            ydbLocalNote(sheetJson))
                        if (showLocalResult(sheetJson, "③")) return@launch
                        // ④ 页面已加载数据深搜整行
                        searchStage = "本地搜整行…"
                        val modelJson = evalJsForResult(
                            webView, ydbModelSearchJs(vin))
                        log.add("④ 本地搜整行(页面数据): " +
                            ydbLocalNote(modelJson))
                        if (showLocalResult(modelJson, "④")) return@launch
                        // ⑤ 官方导出 xlsx 本地搜整行兜底
                        searchStage = "导出表格搜整行…"
                        evalJsForResult(webView, ydbExportSearchStartJs(vin))
                        var exportJson = ""
                        var polls = 0
                        while (polls < 180) {
                            delay(500)
                            polls++
                            val poll = evalJsForResult(
                                webView, YDB_EXPORT_POLL_JS)
                            if (poll.startsWith("running|")) {
                                searchStage = poll.removePrefix("running|")
                                    .ifEmpty { "导出表格搜整行…" }
                            } else if (poll.startsWith("done|")) {
                                exportJson = poll.removePrefix("done|")
                                break
                            } else {
                                log.add("⑤ 导出轮询: $poll")
                                break
                            }
                        }
                        if (exportJson.isNotEmpty()) {
                            log.add("⑤ 导出本地搜整行: " +
                                ydbLocalNote(exportJson))
                            if (showLocalResult(exportJson, "⑤"))
                                return@launch
                        } else {
                            log.add("⑤ 导出超时或无结果")
                        }
                        // 查找框填过但判不准、本地也没命中：留查找结果看
                        if (findResult == "unknown") {
                            Toast.makeText(context,
                                "查找框已填入，请看手机版查找结果",
                                Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                    }
                }
                // 都没定位上：保持手机版不动，简洁诊断，VIN 复制兜底
                context.copyText(vin)
                diagnoseText = "手机版内没定位上（未打开电脑版），" +
                    "完整车架号已复制到剪贴板，可手动查找粘贴。\n" +
                    "车架号后6位：" + vin.takeLast(6) +
                    "\n\n" + log.joinToString("\n")
            } finally {
                searching = false
                searchStage = ""
            }
        }
    }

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
    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
        // 扫码搜索入口：左下角悬浮钮，避开右侧快捷条和底部表格切换栏
        Column(modifier = Modifier.align(Alignment.BottomStart)
            .padding(start = 14.dp, bottom = 88.dp).zIndex(3f)) {
            Button(onClick = { startScanSearch() }, enabled = !searching) {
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
                Button(onClick = { resultDialog = null; startScanSearch() }) {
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
                Button(onClick = { diagnoseText = null; startScanSearch() }) {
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
