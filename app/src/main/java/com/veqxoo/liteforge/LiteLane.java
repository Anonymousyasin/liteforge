package com.veqxoo.liteforge;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.core.content.FileProvider;
import androidx.webkit.Profile;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.util.Locale;

@SuppressLint("SetJavaScriptEnabled")
public final class LiteLane {

    public interface Listener {
        void onLaneFinished(int lane);

        default void onLaneCrashed(int lane) {}
    }

    public static final int EV_FORM_READY = 1;
    public static final int EV_SUBMITTED = 2;
    public static final int EV_CONFIRM = 3;
    public static final int EV_LANDED = 4;
    public static final int EV_CONFIRMED = 5;
    public static final int EV_UNCONFIRMED = 6;
    public static final int EV_FAILED = 7;

    private static final String REG_URL = "https://m.facebook.com/reg/";
    private static final String[] DESKTOP_UAS = {
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/132.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    };

    private static final int S_LOADING = 0;
    private static final int S_FILL = 1;
    private static final int S_COMBO_OPEN = 2;
    private static final int S_COMBO_PICK = 3;
    private static final int S_COMBO_VERIFY = 4;
    private static final int S_VERIFY = 5;
    private static final int S_SUBMIT = 6;
    private static final int S_SUBMIT_WAIT = 7;
    private static final int S_CONFIRM_WAIT = 8;
    private static final int S_CODE_WAIT = 9;
    private static final int S_DONE = 10;
    private static final int S_TEXT_CHECK = 11;
    private static final int S_PFP = 12;

    private static final String[] COMBO_LABELS = {
            "Select day", "Select month", "Select year", "Gender"
    };

    private static final String FORM_READY_JS =
            "(function(){var e=document.querySelector('input[autocomplete=\"given-name\"]');"
                    + "return (e&&document.readyState!=='loading')?'1':'0';})()";

    private static final String RESEND_CODE_JS =
            "(function(){"
                    + "var vis=function(e){return !!e&&!!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var norm=function(t){return String(t||'').replace(/\\s+/g,' ').trim();};"
                    + "var pat=/resend( code)?|send (a )?new code|send code again|didn'?t (get|receive)|get a new code|need a new code/i;"
                    + "var cands=[].slice.call(document.querySelectorAll('button,[role=button],a,div,span')).filter(vis);"
                    + "var el=cands.find(function(c){var t=norm(c.innerText||c.getAttribute('aria-label')||'');return t.length>0&&t.length<60&&pat.test(t);});"
                    + "if(!el)return 'missing';"
                    + "try{el.scrollIntoView({block:'center'});}catch(e){}"
                    + "try{el.click();}catch(e){}"
                    + "return 'ok';"
                    + "})()";

    // Finds each signup field by attribute first, then by visible position, fills it with
    // execCommand insertText (real React/FB event path) with a native-setter fallback,
    // then returns the actual DOM values so Java can verify every field took.
    private static final String FILL_TEXT_JS =
            "(function(p){"
                    + "var vis=function(e){return !!e&&!!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var low=function(s){return String(s||'').toLowerCase();};"
                    + "var attrs=function(e){return low(e.getAttribute('autocomplete'))+' '+low(e.name)+' '+low(e.id)+' '+low(e.getAttribute('aria-label'))+' '+low(e.placeholder);};"
                    + "var inputs=[].slice.call(document.querySelectorAll('input')).filter(vis);"
                    + "var pick=function(kind){"
                    + "var match=function(e){var a=attrs(e);var t=low(e.type);"
                    + "if(kind==='first')return a.indexOf('given-name')>=0||a.indexOf('first')>=0||a.indexOf('fname')>=0;"
                    + "if(kind==='last')return a.indexOf('family-name')>=0||a.indexOf('last')>=0||a.indexOf('lname')>=0||a.indexOf('surname')>=0;"
                    + "if(kind==='email')return a.indexOf('email')>=0||t==='email'||a.indexOf('reg_email')>=0||a.indexOf('mobile')>=0;"
                    + "if(kind==='password')return a.indexOf('new-password')>=0||t==='password'||a.indexOf('pass')>=0;"
                    + "return false;};"
                    + "var list=inputs.filter(match);if(list.length)return list[0];"
                    + "var texts=inputs.filter(function(e){var t=low(e.type);return t==='text'||t==='email'||t==='tel'||t==='password'||t==='';});"
                    + "if(kind==='first'&&texts.length>=1)return texts[0];"
                    + "if(kind==='last'&&texts.length>=2)return texts[1];"
                    + "if(kind==='password'){var pw=inputs.filter(function(e){return low(e.type)==='password';});return pw.length?pw[pw.length-1]:null;}"
                    + "if(kind==='email'){var em=texts.filter(function(e){return low(e.type)==='email';});if(em.length)return em[0];if(texts.length>=3)return texts[2];}"
                    + "return null;};"
                    + "var set=function(el,v){"
                    + "if(!el)return false;"
                    + "try{el.focus();}catch(e){}"
                    + "try{el.setSelectionRange(0,String(el.value||'').length);}catch(e){}"
                    + "try{el.select();}catch(e){}"
                    + "var done=false;"
                    + "try{done=document.execCommand('insertText',false,v);}catch(e){}"
                    + "if(!done||el.value!==v){"
                    + "try{var d=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value');if(d&&d.set)d.set.call(el,v);else el.value=v;}catch(e){el.value=v;}"
                    + "try{el.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:v}));}catch(e){try{el.dispatchEvent(new Event('input',{bubbles:true}));}catch(e2){}}"
                    + "}"
                    + "try{el.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}"
                    + "try{el.blur();}catch(e){}"
                    + "return el.value===v;};"
                    + "var f=pick('first'),l=pick('last'),em=pick('email'),pw=pick('password');"
                    + "var out={first:set(f,p.first),last:set(l,p.last),email:set(em,p.email),password:set(pw,p.password)};"
                    + "out.firstValue=f?String(f.value||''):'';"
                    + "out.lastValue=l?String(l.value||''):'';"
                    + "out.emailValue=em?String(em.value||''):'';"
                    + "out.passwordValue=pw?String(pw.value||''):'';"
                    + "return JSON.stringify(out);"
                    + "})(PAYLOAD)";

    private static final String VERIFY_FORM_JS =
            "(function(){"
                    + "var vis=function(e){return !!e&&!!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var low=function(s){return String(s||'').toLowerCase();};"
                    + "var attrs=function(e){return low(e.getAttribute('autocomplete'))+' '+low(e.name)+' '+low(e.id)+' '+low(e.getAttribute('aria-label'))+' '+low(e.placeholder);};"
                    + "var inputs=[].slice.call(document.querySelectorAll('input')).filter(vis);"
                    + "var pick=function(kind){"
                    + "var match=function(e){var a=attrs(e);var t=low(e.type);"
                    + "if(kind==='first')return a.indexOf('given-name')>=0||a.indexOf('first')>=0||a.indexOf('fname')>=0;"
                    + "if(kind==='last')return a.indexOf('family-name')>=0||a.indexOf('last')>=0||a.indexOf('lname')>=0||a.indexOf('surname')>=0;"
                    + "if(kind==='email')return a.indexOf('email')>=0||t==='email'||a.indexOf('reg_email')>=0||a.indexOf('mobile')>=0;"
                    + "if(kind==='password')return a.indexOf('new-password')>=0||t==='password'||a.indexOf('pass')>=0;"
                    + "return false;};"
                    + "var list=inputs.filter(match);if(list.length)return list[0];"
                    + "var texts=inputs.filter(function(e){var t=low(e.type);return t==='text'||t==='email'||t==='tel'||t==='password'||t==='';});"
                    + "if(kind==='first'&&texts.length>=1)return texts[0];"
                    + "if(kind==='last'&&texts.length>=2)return texts[1];"
                    + "if(kind==='password'){var pw=inputs.filter(function(e){return low(e.type)==='password';});return pw.length?pw[pw.length-1]:null;}"
                    + "if(kind==='email'){var em=texts.filter(function(e){return low(e.type)==='email';});if(em.length)return em[0];if(texts.length>=3)return texts[2];}"
                    + "return null;};"
                    + "var f=pick('first'),l=pick('last'),em=pick('email'),pw=pick('password');"
                    + "return JSON.stringify({first:f?String(f.value||''):'',last:l?String(l.value||''):'',email:em?String(em.value||''):'',password:pw?String(pw.value||''):''});"
                    + "})()";

    // Native <select> detected -> "native"; custom dropdown opened with a single click -> "1".
    private static final String OPEN_COMBO_JS =
            "(function(label,mode){"
                    + "var norm=function(t){return String(t||'').replace(/\\s+/g,' ').trim().toLowerCase();};"
                    + "var vis=function(e){return !!e&&!!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var ll=label.toLowerCase();"
                    + "var kind=ll.indexOf('day')>=0?'day':ll.indexOf('month')>=0?'month':ll.indexOf('year')>=0?'year':'gender';"
                    + "var sels=[].slice.call(document.querySelectorAll('select'));"
                    + "for(var i=0;i<sels.length;i++){var s=sels[i];var a=norm(s.getAttribute('aria-label')+' '+s.name+' '+s.id);var ok=false;"
                    + "if(kind==='day')ok=a.indexOf('day')>=0;"
                    + "else if(kind==='month')ok=a.indexOf('month')>=0;"
                    + "else if(kind==='year')ok=a.indexOf('year')>=0;"
                    + "else ok=a.indexOf('sex')>=0||a.indexOf('gender')>=0;"
                    + "if(ok)return 'native';}"
                    + "var all=[].slice.call(document.querySelectorAll('[aria-label]'));"
                    + "var el=all.find(function(e){return norm(e.getAttribute('aria-label'))===norm(label)&&vis(e);})"
                    + "||all.find(function(e){return norm(e.getAttribute('aria-label'))===norm(label);});"
                    + "if(!el)return 'missing';"
                    + "try{el.scrollIntoView({block:'center'});}catch(e){}"
                    + "try{el.focus({preventScroll:true});}catch(e){}"
                    + "if(mode===1){['pointerdown','mousedown','pointerup','mouseup','click'].forEach(function(t){var C=t.indexOf('pointer')===0?PointerEvent:MouseEvent;try{el.dispatchEvent(new C(t,{bubbles:true,cancelable:true,view:window,button:0}));}catch(e){}});}"
                    + "else{try{el.click();}catch(e){}}"
                    + "return '1';"
                    + "})(LABEL,MODE)";

    private static final String PICK_OPTION_JS =
            "(function(want,label,mode){"
                    + "var norm=function(t){return String(t||'').replace(/\\s+/g,' ').trim();};"
                    + "var low=function(t){return norm(t).toLowerCase();};"
                    + "var vis=function(e){return !!e&&!!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var ll=label.toLowerCase();"
                    + "var kind=ll.indexOf('day')>=0?'day':ll.indexOf('month')>=0?'month':ll.indexOf('year')>=0?'year':'gender';"
                    + "var w=low(want);"
                    + "var match=function(text){var t=low(text);if(!t)return 0;if(t===w)return 3;if(t.indexOf(w)===0)return 2;if(w.indexOf(t)===0&&t.length>1)return 2;if(t.indexOf(w)>=0)return 1;return 0;};"
                    + "var sels=[].slice.call(document.querySelectorAll('select'));"
                    + "for(var i=0;i<sels.length;i++){var s=sels[i];var a=low(s.getAttribute('aria-label')+' '+s.name+' '+s.id);var ok=false;"
                    + "if(kind==='day')ok=a.indexOf('day')>=0;"
                    + "else if(kind==='month')ok=a.indexOf('month')>=0;"
                    + "else if(kind==='year')ok=a.indexOf('year')>=0;"
                    + "else ok=a.indexOf('sex')>=0||a.indexOf('gender')>=0;"
                    + "if(!ok)continue;"
                    + "var opts=[].slice.call(s.options||[]);var best=null,bs=0;"
                    + "for(var j=0;j<opts.length;j++){var o=opts[j];var sc=Math.max(match(o.text),match(o.value));if(sc>bs){bs=sc;best=o;}}"
                    + "if(best){try{best.selected=true;}catch(e){}s.value=best.value;"
                    + "try{s.dispatchEvent(new Event('input',{bubbles:true}));}catch(e){}"
                    + "try{s.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}"
                    + "return 'ok';}}"
                    + "var radios=kind==='gender'?[].slice.call(document.querySelectorAll('input[type=radio],input[type=checkbox]')):[];"
                    + "for(var r=0;r<radios.length;r++){var rb=radios[r];var txt=rb.getAttribute('aria-label')||'';"
                    + "if(!txt&&rb.id){var lb=document.querySelector('label[for=\"'+rb.id+'\"]');if(lb)txt=lb.innerText||lb.textContent||'';}"
                    + "if(!txt&&rb.closest){var cl=rb.closest('label');if(cl)txt=cl.innerText||cl.textContent||'';}"
                    + "if(match(txt)>=2){try{rb.click();}catch(e){}try{rb.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}return 'ok';}}"
                    + "var sel='[role=option],[role=menuitem],[role=menuitemradio],[role=menuitemcheckbox],[data-value]';"
                    + "var cands=[].slice.call(document.querySelectorAll(sel)).filter(function(e){if(!vis(e))return false;var t=norm(e.innerText||e.textContent||'');return t.length>0&&t.length<40;});"
                    + "var extra=[].slice.call(document.querySelectorAll('div,span,li,a')).filter(function(e){if(!vis(e))return false;var t=norm(e.innerText||e.textContent||'');if(!t||t.length>=40)return false;var p=e.parentElement;if(!p)return false;var pr=p.getAttribute('role')||'';return pr==='listbox'||pr==='menu'||pr==='dialog';});"
                    + "var pool=cands.concat(extra);"
                    + "var best2=null,bs2=0;"
                    + "for(var k=0;k<pool.length;k++){var sc2=match(pool[k].innerText||pool[k].textContent||'');if(sc2>bs2){bs2=sc2;best2=pool[k];}}"
                    + "if(!best2)return 'miss';"
                    + "try{best2.scrollIntoView({block:'center'});}catch(e){}"
                    + "if(mode===1){['pointerdown','mousedown','pointerup','mouseup','click'].forEach(function(t){var C=t.indexOf('pointer')===0?PointerEvent:MouseEvent;try{best2.dispatchEvent(new C(t,{bubbles:true,cancelable:true,view:window,button:0}));}catch(e){}});}"
                    + "else{try{best2.click();}catch(e){}}"
                    + "return 'ok';"
                    + "})(WANT,LABEL,MODE)";

    private static final String READ_COMBO_JS =
            "(function(label){"
                    + "var norm=function(t){return String(t||'').replace(/\\s+/g,' ').trim();};"
                    + "var low=function(t){return norm(t).toLowerCase();};"
                    + "var ll=label.toLowerCase();"
                    + "var kind=ll.indexOf('day')>=0?'day':ll.indexOf('month')>=0?'month':ll.indexOf('year')>=0?'year':'gender';"
                    + "var sels=[].slice.call(document.querySelectorAll('select'));"
                    + "for(var i=0;i<sels.length;i++){var s=sels[i];var a=low(s.getAttribute('aria-label')+' '+s.name+' '+s.id);var ok=false;"
                    + "if(kind==='day')ok=a.indexOf('day')>=0;"
                    + "else if(kind==='month')ok=a.indexOf('month')>=0;"
                    + "else if(kind==='year')ok=a.indexOf('year')>=0;"
                    + "else ok=a.indexOf('sex')>=0||a.indexOf('gender')>=0;"
                    + "if(ok&&s.selectedIndex>=0&&s.options[s.selectedIndex]){var ot=norm(s.options[s.selectedIndex].text);if(ot&&low(ot).indexOf('select')!==0)return ot;}}"
                    + "var radios=kind==='gender'?[].slice.call(document.querySelectorAll('input[type=radio],input[type=checkbox]')):[];"
                    + "for(var r=0;r<radios.length;r++){var rb=radios[r];if(!rb.checked)continue;var txt=rb.getAttribute('aria-label')||'';"
                    + "if(!txt&&rb.id){var lb=document.querySelector('label[for=\"'+rb.id+'\"]');if(lb)txt=lb.innerText||lb.textContent||'';}"
                    + "if(!txt&&rb.closest){var cl=rb.closest('label');if(cl)txt=cl.innerText||cl.textContent||'';}"
                    + "if(txt&&low(txt).length<30)return norm(txt);}"
                    + "var all=[].slice.call(document.querySelectorAll('[aria-label]'));"
                    + "var el=all.find(function(e){return low(e.getAttribute('aria-label'))===low(label);});"
                    + "if(!el)return '';"
                    + "var lines=String(el.innerText||el.textContent||'').split('\\n').map(norm).filter(Boolean);"
                    + "if(lines.length)return lines[lines.length-1];"
                    + "return norm(el.getAttribute('data-value')||el.value||'');"
                    + "})(LABEL)";

    private static final String SUBMIT_JS =
            "(function(mode){"
                    + "var vis=function(e){return !!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var norm=function(t){return String(t||'').replace(/\\s+/g,' ').trim().toLowerCase();};"
                    + "var label=function(e){return norm(e.innerText||e.value||e.getAttribute('aria-label')||'');};"
                    + "var all=[].slice.call(document.querySelectorAll('button,[role=button],input[type=submit]')).filter(vis);"
                    + "var btn=all.find(function(e){return label(e)==='submit';})"
                    + "||all.find(function(e){return /^(sign ?up|create( a)?( new)? account|create account|get started|continue|next)$/.test(label(e));});"
                    + "if(!btn)return JSON.stringify({status:'missing'});"
                    + "if(btn.disabled===true||btn.getAttribute('aria-disabled')==='true'||(btn.closest&&btn.closest('[aria-disabled=\"true\"]')))return JSON.stringify({status:'disabled'});"
                    + "btn.scrollIntoView({block:'center'});"
                    + "try{btn.focus({preventScroll:true});}catch(e){}"
                    + "var res='clicked';"
                    + "if(mode===1){"
                    + "var f=btn.form||(btn.closest&&btn.closest('form'));"
                    + "if(f){try{if(typeof f.requestSubmit==='function')f.requestSubmit(btn);else f.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));res='submitted';}catch(e){res='submitfail';}}"
                    + "else{res='noform';}"
                    + "}else if(mode===2){"
                    + "['pointerdown','mousedown','pointerup','mouseup','click'].forEach(function(t){var C=t.indexOf('pointer')===0?PointerEvent:MouseEvent;try{btn.dispatchEvent(new C(t,{bubbles:true,cancelable:true,view:window,button:0}));}catch(e){}});"
                    + "res='clicked';"
                    + "}else{try{btn.click();}catch(e){res='clickfail';}}"
                    + "return JSON.stringify({status:res,mode:mode});"
                    + "})(MODE)";

    private static final String PAGE_STATE_JS =
            "(function(){"
                    + "var vis=function(e){return !!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var norm=function(t){return String(t||'').replace(/\\s+/g,' ').trim();};"
                    + "var body=document.body?document.body.innerText:'';"
                    + "var low=body.toLowerCase();"
                    + "var codeEl=document.querySelector('input[autocomplete=\"one-time-code\"],input[placeholder*=\"confirmation code\" i],input[aria-label*=\"confirmation code\" i],input[name=\"code\"]');"
                    + "var href=location.href.toLowerCase();"
                    + "var confirm=!!codeEl||/confirmation code|confirm your account|confirm your email|enter the code|enter code|enter confirmation|we sent .{0,24}code|6-digit code|security code/.test(low)||/confirmemail|checkpoint/.test(href);"
                    + "var errPat=/please (enter|choose|select|provide|try)|is required|enter your name|enter a valid|must (be|enter|choose|select)|already in use|something went wrong|try again later|incorrect|invalid|wrong code|too many/i;"
                    + "var alert='';"
                    + "var nodes=[].slice.call(document.querySelectorAll('[role=alert],[aria-invalid=\"true\"],[data-sigil=\"error\"]')).filter(vis);"
                    + "for(var i=0;i<nodes.length&&!alert;i++){var t=norm(nodes[i].innerText||nodes[i].getAttribute('aria-label')||'');if(t.length>1&&t.length<220&&errPat.test(t))alert=t.toLowerCase();}"
                    + "if(!alert){var leaf=[].slice.call(document.querySelectorAll('div,span,p')).filter(function(e){return vis(e)&&e.children.length===0&&e.innerText&&e.innerText.length<180&&errPat.test(e.innerText);});if(leaf.length)alert=norm(leaf[0].innerText).toLowerCase();}"
                    + "var m=low.match(/(?:incorrect|wrong code|invalid|already in use|too many|something went wrong|try again later|couldn't complete|could not complete)[^\\n]{0,110}/);"
                    + "var phrase=m?m[0].trim():'';"
                    + "var btn=[].slice.call(document.querySelectorAll('button,[role=button],input[type=submit]')).filter(vis).find(function(e){var t=norm(e.innerText||e.value||'').toLowerCase();return t==='submit'||/^(sign ?up|create( a)?( new)? account|create account|get started)$/.test(t);});"
                    + "var dis=btn?(btn.disabled===true||btn.getAttribute('aria-disabled')==='true'):false;"
                    + "return JSON.stringify({url:location.href,confirm:confirm,code:!!codeEl,alert:alert,phrase:phrase,len:body.length,btn:!!btn,disabled:dis,ready:document.readyState,title:document.title});"
                    + "})()";

    private static final String FILL_CODE_JS =
            "(function(code){"
                    + "var vis=function(e){return !!e&&!!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var fire=function(el){try{el.scrollIntoView({block:'center'});}catch(e){}try{el.focus({preventScroll:true});}catch(e){}try{el.click();}catch(e){}};"
                    + "var set=function(el,v){el.focus();try{el.setSelectionRange(0,String(el.value||'').length);}catch(e){}try{el.select();}catch(e){}"
                    + "var ok=false;try{ok=document.execCommand('insertText',false,v);}catch(e){}"
                    + "if(!ok||el.value!==v){var d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');if(d&&d.set)d.set.call(el,v);else el.value=v;"
                    + "try{el.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:v}));}catch(e){try{el.dispatchEvent(new Event('input',{bubbles:true}));}catch(e2){}}}"
                    + "try{el.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}"
                    + "return el.value===v;};"
                    + "var digits=String(code||'').replace(/\\D/g,'');"
                    + "var seg=[].slice.call(document.querySelectorAll('input')).filter(function(e){return vis(e)&&e.maxLength===1&&(!e.type||e.type==='tel'||e.type==='number'||e.type==='text');});"
                    + "if(seg.length>=4&&digits.length>0){"
                    + "var n=Math.min(seg.length,digits.length);"
                    + "for(var i=0;i<n;i++)set(seg[i],digits.charAt(i));"
                    + "try{seg[n-1].blur();}catch(e){}"
                    + "var btn=[].slice.call(document.querySelectorAll('button,[role=button],input[type=submit]')).filter(vis).find(function(b){return /continue|confirm|next|submit|verify|done/i.test(b.innerText||b.value||'');});"
                    + "if(btn)fire(btn);"
                    + "return 'ok';"
                    + "}"
                    + "var sels=['input[autocomplete=\"one-time-code\"]','input[placeholder*=\"confirmation code\" i]',"
                    + "'input[aria-label*=\"confirmation code\" i]','input[placeholder*=\"code\" i]','input[aria-label*=\"code\" i]',"
                    + "'input[name*=\"code\" i]','input[id*=\"code\" i]','input[type=\"tel\"]','input[type=\"number\"]','input[type=\"text\"]'];"
                    + "var el=null;"
                    + "for(var i=0;i<sels.length&&!el;i++){var list=[].slice.call(document.querySelectorAll(sels[i])).filter(vis);if(list.length)el=list[0];}"
                    + "if(!el)return 'missing';"
                    + "set(el,code);"
                    + "try{el.blur();}catch(e){}"
                    + "var btn=[].slice.call(document.querySelectorAll('button,[role=button],input[type=submit]')).filter(vis)"
                    + ".find(function(b){return /continue|confirm|next|submit|verify|done/i.test(b.innerText||b.value||'');});"
                    + "if(btn){fire(btn);}else{"
                    + "el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true}));"
                    + "el.dispatchEvent(new KeyboardEvent('keyup',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true}));}"
                    + "return 'ok';"
                    + "})(CODE)";

    // Post-signup profile photo. Best-effort: the account is already valid, so
    // every step is bounded and a miss never fails the lane. The image comes
    // from free unlimited endpoints (RandomImage), gets injected into the
    // page's file input as a DataTransfer payload, and the WebView file
    // chooser is answered directly if Facebook opens one instead.
    private static final String PFP_PROFILE_URL = "https://m.facebook.com/profile.php";
    private static final long PFP_BUDGET_MS = 15000L;

    private static final String PFP_TRIGGER_JS =
            "(function(){"
                    + "var vis=function(e){return !!e&&!!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var label=function(e){return ((e.getAttribute&&(e.getAttribute('aria-label')||''))+' '+(e.innerText||e.textContent||'')).replace(/\\s+/g,' ').trim();};"
                    + "var href=function(e){return (e.getAttribute&&(e.getAttribute('href')||''))||'';};"
                    + "var inputs=[].slice.call(document.querySelectorAll('input[type=file]'));"
                    + "if(inputs.length)return 'input';"
                    + "var nodes=[].slice.call(document.querySelectorAll('a,div,span,button,[role=button]')).filter(vis);"
                    + "var el=nodes.find(function(e){var t=label(e);if(/\\/(profile[\\/._-]?(picture|photo)|avatar|photo\\.php)/i.test(href(e)))return true;return t.length>0&&t.length<70&&/profile (picture|photo)|update (profile )?(picture|photo)|change (profile )?(picture|photo)|edit profile|avatar/i.test(t);});"
                    + "if(!el){var img=[].slice.call(document.querySelectorAll('img')).filter(function(e){return vis(e)&&/profile|avatar/i.test((e.getAttribute('alt')||'')+' '+(e.getAttribute('src')||''));})[0];if(img)el=img.closest('a,[role=button]')||img;}"
                    + "if(!el)return 'missing:'+location.href.slice(0,80);"
                    + "try{el.scrollIntoView({block:'center'});}catch(e){}"
                    + "try{el.click();}catch(e){return 'clickfail';}"
                    + "return 'clicked';"
                    + "})()";

    private static final String PFP_SET_JS =
            "(function(b64){"
                    + "var vis=function(e){return !!e&&!!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var bin=atob(b64);var arr=new Uint8Array(bin.length);for(var i=0;i<bin.length;i++)arr[i]=bin.charCodeAt(i);"
                    + "var file=new File([arr],'avatar.jpg',{type:'image/jpeg'});"
                    + "var inputs=[].slice.call(document.querySelectorAll('input[type=file]'));"
                    + "var input=inputs.find(function(e){var a=(e.accept||'').toLowerCase();return a.indexOf('image')>=0;})||inputs[0];"
                    + "if(input){"
                    + "try{var dt=new DataTransfer();dt.items.add(file);input.files=dt.files;}catch(e){return 'dt-fail';}"
                    + "try{input.dispatchEvent(new Event('input',{bubbles:true}));}catch(e){}"
                    + "try{input.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}"
                    + "return 'set';}"
                    + "var btn=[].slice.call(document.querySelectorAll('button,[role=button],div,span,a')).filter(vis).find(function(e){var t=(e.innerText||e.textContent||'').trim().toLowerCase();return t.length<60&&/upload (photo|picture)|choose (photo|picture)|select (photo|picture)|add photo|change photo/i.test(t);});"
                    + "if(!btn)return 'no-input';"
                    + "try{btn.click();}catch(e){return 'clickfail';}"
                    + "return 'upload-clicked';"
                    + "})(B64)";

    private static final String PFP_SAVE_JS =
            "(function(){"
                    + "var vis=function(e){return !!e&&!!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var nodes=[].slice.call(document.querySelectorAll('button,[role=button],div,span,a')).filter(vis);"
                    + "var btn=nodes.find(function(e){var t=(e.innerText||e.textContent||'').trim().toLowerCase();return t==='save'||t==='save photo'||t==='save changes'||t==='done'||t==='set as profile picture';});"
                    + "if(!btn)return 'no-save';"
                    + "try{btn.click();}catch(e){return 'clickfail';}"
                    + "return 'saved';"
                    + "})()";

    private final Context context;
    private final int lane;
    private final String first;
    private final String last;
    private final String email;
    private final String password;
    private final String day;
    private final String month;
    private final String year;
    private final String gender;
    private final Profile profile;
    private final String profileName;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final long startedAt = System.currentTimeMillis();

    private WebView web;
    private boolean crashed;
    private CookieManager cookies;
    private boolean tickScheduled;
    private boolean destroyed;
    private boolean formReported;
    private int state = S_LOADING;
    private int comboIndex;
    private int comboRetries;
    private int comboRounds;
    private int verifyRounds;
    private int submitTries;
    private long submitAt;
    private long submitStartedAt;
    private long submitChangedAt;
    private String lastStateUrl = "";
    private int lastStateLen = -1;
    private boolean lastStateBtn;
    private int submitMode;
    private int disabledTries;
    private int recoverCount;
    private int softRejects;
    private int fillTries;
    private int fillEmpty;
    private int emptyChecks;
    private int blankReloads;
    private int resendCount;
    private long resendAt;
    private boolean confirmReported;
    private volatile String pendingCode;
    private String activeCode = "";
    private int codeAttempts;
    private long confirmAt;
    private long codeAt;
    private String uid = "";
    private String cookieHeader = "";
    private final boolean pfpEnabled;
    private boolean pfpRan;
    private int pfpStep;
    private int pfpTries;
    private int pfpSaveTries;
    private long pfpAt;
    private String pfpBase64 = "";
    private File pfpFile;
    private boolean pfpFetchDone;
    private String pendingUid = "";
    private int pendingType;
    private String pendingLabel = "";

    public LiteLane(Context context, int lane, String first, String last,
                    String email, String password, String day, String month,
                    String year, String gender, Profile profile, String profileName,
                    Listener listener) {
        this.context = context;
        this.lane = lane;
        this.first = first;
        this.last = last;
        this.email = email;
        this.password = password;
        this.day = day;
        this.month = month;
        this.year = year;
        this.gender = gender;
        this.profile = profile;
        this.profileName = profileName;
        this.listener = listener;
        this.pfpEnabled = context.getSharedPreferences("liteforge", Context.MODE_PRIVATE)
                .getBoolean("pfp", true);
    }

    public WebView getView() {
        return web;
    }

    public void start() {
        web = new WebView(context);
        web.setBackgroundColor(Color.parseColor("#14110F"));

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setUserAgentString(DESKTOP_UAS[Math.abs(lane) % DESKTOP_UAS.length]);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setLoadsImagesAutomatically(true);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        cookies = profile != null ? profile.getCookieManager() : CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (!destroyed) schedule(300);
            }

            @Override
            public boolean onRenderProcessGone(WebView view,
                                               android.webkit.RenderProcessGoneDetail detail) {
                if (!destroyed) {
                    destroyed = true;
                    crashed = true;
                    state = S_DONE;
                    handler.removeCallbacksAndMessages(null);
                    log("renderer crashed · respawning");
                    if (listener != null) listener.onLaneCrashed(lane);
                }
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        android.webkit.WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    log("page error · " + error.getErrorCode());
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage message) {
                return true;
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                            FileChooserParams params) {
                if (pfpFile == null) return false;
                try {
                    Uri uri = FileProvider.getUriForFile(context,
                            context.getPackageName() + ".files", pfpFile);
                    callback.onReceiveValue(new Uri[]{uri});
                    log("pfp · file chooser served");
                    return true;
                } catch (Throwable error) {
                    log("pfp · chooser failed · " + error.getClass().getSimpleName());
                    callback.onReceiveValue(null);
                    return true;
                }
            }
        });

        if (profileName != null) {
            try {
                WebViewCompat.setProfile(web, profileName);
            } catch (Throwable error) {
                log("profile attach failed · " + error.getClass().getSimpleName());
            }
        }

        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(web, Stealth.JS,
                        java.util.Collections.singleton("*"));
            } else {
                log("stealth · document-start unsupported");
            }
        } catch (Throwable error) {
            log("stealth inject failed · " + error.getClass().getSimpleName());
        }

        stage("opening");
        log("opening lite signup · " + email);
        web.loadUrl(REG_URL);
        schedule(1200);
    }

    public void enterCode(String code) {
        pendingCode = code;
        log("otp received · " + code);
        schedule(150);
    }

    public void forceSave() {
        if (destroyed || state == S_DONE) return;
        String current = readUid();
        if (current.isEmpty()) current = uid;
        if (current.isEmpty()) {
            fail("no otp · no session");
            return;
        }
        land(current, EV_UNCONFIRMED, "unconfirmed");
    }

    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        state = S_DONE;
        handler.removeCallbacksAndMessages(null);
        if (web != null) {
            try {
                if (!crashed) {
                    web.stopLoading();
                    web.loadUrl("about:blank");
                }
                web.destroy();
            } catch (Throwable ignored) {}
            web = null;
        }
    }

    private void schedule(long delay) {
        if (destroyed || tickScheduled) return;
        tickScheduled = true;
        handler.postDelayed(() -> {
            tickScheduled = false;
            try {
                tick();
            } catch (Throwable error) {
                fail("lane crash · " + error.getClass().getSimpleName());
            }
        }, delay);
    }

    private void tick() {
        if (destroyed) return;
        switch (state) {
            case S_LOADING:
                tickLoading();
                break;
            case S_FILL:
                tickFill();
                break;
            case S_COMBO_OPEN:
                tickComboOpen();
                break;
            case S_COMBO_PICK:
                tickComboPick();
                break;
            case S_COMBO_VERIFY:
                tickComboVerify();
                break;
            case S_VERIFY:
                tickVerify();
                break;
            case S_SUBMIT:
                tickSubmit();
                break;
            case S_SUBMIT_WAIT:
                tickSubmitWait();
                break;
            case S_CONFIRM_WAIT:
                tickConfirmWait();
                break;
            case S_CODE_WAIT:
                tickCodeWait();
                break;
            case S_TEXT_CHECK:
                tickTextCheck();
                break;
            case S_PFP:
                tickPfp();
                break;
            default:
                break;
        }
    }

    private void tickLoading() {
        if (System.currentTimeMillis() - startedAt > 190000L) {
            fail("form never rendered");
            return;
        }
        js(FORM_READY_JS, value -> {
            if ("1".equals(value)) {
                formReported = true;
                stage("form ready");
                NativeEngine.laneEvent(lane, EV_FORM_READY, "");
                state = S_FILL;
                schedule(80);
            } else {
                schedule(450);
            }
        });
    }

    private String textPayload() {
        return "{"
                + "\"first\":" + JSONObject.quote(first) + ","
                + "\"last\":" + JSONObject.quote(last) + ","
                + "\"email\":" + JSONObject.quote(email) + ","
                + "\"password\":" + JSONObject.quote(password)
                + "}";
    }

    private void tickFill() {
        js(FILL_TEXT_JS.replace("PAYLOAD", textPayload()), value -> {
            if (destroyed || state != S_FILL) return;
            boolean firstOk = false;
            boolean lastOk = false;
            boolean emailOk = false;
            boolean passwordOk = false;
            try {
                JSONObject out = new JSONObject(value);
                firstOk = first.equals(out.optString("firstValue", ""));
                lastOk = last.equals(out.optString("lastValue", ""));
                emailOk = email.equalsIgnoreCase(out.optString("emailValue", ""));
                passwordOk = password.equals(out.optString("passwordValue", ""));
            } catch (Throwable ignored) {}
            if (!(firstOk && lastOk && emailOk && passwordOk)) {
                if (!firstOk && !lastOk && !emailOk && !passwordOk) {
                    fillEmpty++;
                    if (fillEmpty >= 3) {
                        if (blankReloads < 1) {
                            blankReloads++;
                            fillEmpty = 0;
                            fillTries = 0;
                            log("form blank · reloading");
                            stage("opening");
                            state = S_LOADING;
                            if (web != null) web.loadUrl(REG_URL);
                            schedule(1200);
                        } else {
                            fail("form stayed blank");
                        }
                        return;
                    }
                } else {
                    fillEmpty = 0;
                }
                fillTries++;
                if (fillTries > 30) {
                    String missing = "";
                    if (!firstOk) missing += " first";
                    if (!lastOk) missing += " last";
                    if (!emailOk) missing += " email";
                    if (!passwordOk) missing += " password";
                    fail("form fill failed ·" + missing);
                } else {
                    schedule(300);
                }
                return;
            }
            fillTries = 0;
            fillEmpty = 0;
            verifyRounds = 0;
            comboRounds = 0;
            emptyChecks = 0;
            state = S_TEXT_CHECK;
            schedule(260);
        });
    }

    private void tickTextCheck() {
        js(VERIFY_FORM_JS, value -> {
            if (destroyed || state != S_TEXT_CHECK) return;
            boolean firstOk = false;
            boolean lastOk = false;
            boolean emailOk = false;
            boolean passwordOk = false;
            try {
                JSONObject out = new JSONObject(value);
                firstOk = first.equals(out.optString("first", ""));
                lastOk = last.equals(out.optString("last", ""));
                emailOk = email.equalsIgnoreCase(out.optString("email", ""));
                passwordOk = password.equals(out.optString("password", ""));
            } catch (Throwable ignored) {}
            if (firstOk && lastOk && emailOk && passwordOk) {
                stage("filling");
                comboIndex = 0;
                comboRetries = 0;
                state = S_COMBO_OPEN;
                schedule(60);
                return;
            }
            if (!firstOk && !lastOk && !emailOk && !passwordOk) {
                emptyChecks++;
                if (emptyChecks >= 3) {
                    if (blankReloads < 1) {
                        blankReloads++;
                        emptyChecks = 0;
                        fillTries = 0;
                        log("form blank · reloading");
                        stage("opening");
                        state = S_LOADING;
                        if (web != null) web.loadUrl(REG_URL);
                        schedule(1200);
                    } else {
                        fail("form stayed blank");
                    }
                    return;
                }
            }
            fillTries++;
            if (fillTries > 30) {
                fail("form did not hold values");
            } else {
                state = S_FILL;
                schedule(220);
            }
        });
    }

    private void tickComboOpen() {
        if (comboIndex >= COMBO_LABELS.length) {
            state = S_VERIFY;
            schedule(80);
            return;
        }
        String label = COMBO_LABELS[comboIndex];
        String openScript = OPEN_COMBO_JS
                .replace("LABEL", JSONObject.quote(label))
                .replace("MODE", String.valueOf(comboRetries % 2));
        js(openScript, value -> {
            if (destroyed || state != S_COMBO_OPEN) return;
            if ("native".equals(value)) {
                state = S_COMBO_PICK;
                schedule(90);
                return;
            }
            if (!"1".equals(value)) {
                comboRetries++;
                if (comboRetries > 10) {
                    log("combo missing · " + label);
                    nextCombo();
                } else {
                    schedule(250);
                }
                return;
            }
            state = S_COMBO_PICK;
            schedule(620);
        });
    }

    private void tickComboPick() {
        final String label = COMBO_LABELS[comboIndex];
        final String want = comboValue(comboIndex);
        String script = PICK_OPTION_JS
                .replace("WANT", JSONObject.quote(want))
                .replace("LABEL", JSONObject.quote(label))
                .replace("MODE", String.valueOf(comboRetries % 2));
        js(script, value -> {
            if (destroyed || state != S_COMBO_PICK) return;
            if ("ok".equals(value)) {
                state = S_COMBO_VERIFY;
                schedule(380);
            } else {
                comboRetries++;
                if (comboRetries >= 4) {
                    log("combo did not pick · " + label + " = " + want);
                    nextCombo();
                } else {
                    state = S_COMBO_OPEN;
                    schedule(220);
                }
            }
        });
    }

    private void tickComboVerify() {
        final String label = COMBO_LABELS[comboIndex];
        final String want = comboValue(comboIndex);
        js(READ_COMBO_JS.replace("LABEL", JSONObject.quote(label)), value -> {
            if (destroyed || state != S_COMBO_VERIFY) return;
            String got = value == null ? "" : value.trim();
            if (comboMatches(got, want)) {
                nextCombo();
            } else {
                comboRetries++;
                if (comboRetries >= 5) {
                    log("combo readback mismatch · " + label + " want " + want + " got '" + got + "'");
                    nextCombo();
                } else {
                    state = S_COMBO_OPEN;
                    schedule(180);
                }
            }
        });
    }

    private boolean comboMatches(String got, String want) {
        if (got == null || got.isEmpty() || want == null || want.isEmpty()) return false;
        String g = got.toLowerCase(Locale.ROOT);
        String w = want.toLowerCase(Locale.ROOT);
        if (g.equals(w)) return true;
        if (g.contains(w)) return true;
        return false;
    }

    private void nextCombo() {
        comboIndex++;
        comboRetries = 0;
        state = S_COMBO_OPEN;
        schedule(60);
    }

    private String comboValue(int index) {
        switch (index) {
            case 0: return day;
            case 1: return month;
            case 2: return year;
            default: return gender;
        }
    }

    private void tickVerify() {
        js(VERIFY_FORM_JS, value -> {
            if (destroyed || state != S_VERIFY) return;
            boolean firstOk = false;
            boolean lastOk = false;
            boolean emailOk = false;
            boolean passwordOk = false;
            try {
                JSONObject out = new JSONObject(value);
                firstOk = first.equals(out.optString("first", ""));
                lastOk = last.equals(out.optString("last", ""));
                emailOk = email.equalsIgnoreCase(out.optString("email", ""));
                passwordOk = password.equals(out.optString("password", ""));
            } catch (Throwable ignored) {}
            if (!(firstOk && lastOk && emailOk && passwordOk)) {
                verifyRounds++;
                if (verifyRounds > 8) {
                    fail("form fields would not hold");
                    return;
                }
                log("text fields lost · refilling");
                stage("refilling");
                fillTries = 0;
                fillEmpty = 0;
                comboIndex = 0;
                comboRetries = 0;
                state = S_FILL;
                schedule(200);
                return;
            }
            verifyCombos(0);
        });
    }

    private void verifyCombos(final int index) {
        if (destroyed || state != S_VERIFY) return;
        if (index >= COMBO_LABELS.length) {
            comboRounds = 0;
            comboIndex = 0;
            stage("submitting");
            state = S_SUBMIT;
            // Human pacing: a form filled and submitted in under a second is a
            // bot signature; spread the first click too.
            schedule(900 + (long) (Math.random() * 2400));
            return;
        }
        final String label = COMBO_LABELS[index];
        final String want = comboValue(index);
        js(READ_COMBO_JS.replace("LABEL", JSONObject.quote(label)), value -> {
            if (destroyed || state != S_VERIFY) return;
            String got = value == null ? "" : value.trim();
            if (comboMatches(got, want)) {
                verifyCombos(index + 1);
                return;
            }
            comboRounds++;
            if (comboRounds > 8) {
                fail("could not set " + label + " = " + want + " · got '" + got + "'");
                return;
            }
            log("combo verify failed · " + label + " = " + want + " · got '" + got + "'");
            comboIndex = index;
            comboRetries = 0;
            state = S_COMBO_OPEN;
            schedule(180);
        });
    }

    private void tickSubmit() {
        if (System.currentTimeMillis() - startedAt > 240000L) {
            fail("submit button missing");
            return;
        }
        final int mode = submitMode;
        js(SUBMIT_JS.replace("MODE", String.valueOf(mode)), value -> {
            if (destroyed || state != S_SUBMIT) return;
            String status = "";
            try {
                status = new JSONObject(value).optString("status", "");
            } catch (Throwable ignored) {}
            if ("clicked".equals(status) || "submitted".equals(status)) {
                long now = System.currentTimeMillis();
                submitTries++;
                disabledTries = 0;
                if (submitTries == 1) {
                    submitStartedAt = now;
                    stage("submitted");
                    NativeEngine.laneEvent(lane, EV_SUBMITTED, "");
                }
                submitAt = now;
                submitChangedAt = now;
                lastStateUrl = "";
                lastStateLen = -1;
                lastStateBtn = false;
                submitMode = (submitMode + 1) % 3;
                log("submit fired · try " + submitTries + " · mode " + mode);
                state = S_SUBMIT_WAIT;
                schedule(400);
                return;
            }
            if ("disabled".equals(status)) {
                disabledTries++;
                if (disabledTries > 16 && recoverCount < 3) {
                    recoverCount++;
                    disabledTries = 0;
                    submitTries = 0;
                    submitMode = 0;
                    comboIndex = 0;
                    comboRetries = 0;
                    comboRounds = 0;
                    fillTries = 0;
                    log("submit disabled · refilling");
                    stage("refilling");
                    state = S_FILL;
                    schedule(250);
                } else if (disabledTries > 30) {
                    fail("submit stayed disabled");
                } else {
                    schedule(600);
                }
                return;
            }
            if ("noform".equals(status) || "submitfail".equals(status)) {
                submitMode = (submitMode + 1) % 3;
                schedule(450);
                return;
            }
            js(PAGE_STATE_JS, page -> {
                if (destroyed || state != S_SUBMIT) return;
                boolean confirm = false;
                try {
                    confirm = new JSONObject(page).optBoolean("confirm");
                } catch (Throwable ignored) {}
                if (confirm) {
                    enterConfirm();
                    return;
                }
                String currentUid = readUid();
                if (!currentUid.isEmpty()) {
                    land(currentUid, EV_LANDED, "landed");
                    return;
                }
                if (System.currentTimeMillis() - startedAt > 240000L) {
                    fail("submit button missing");
                } else {
                    schedule(400);
                }
            });
        });
    }

    private void tickSubmitWait() {
        js(PAGE_STATE_JS, value -> {
            if (destroyed || state != S_SUBMIT_WAIT) return;
            boolean confirm = false;
            boolean btn = false;
            String url = "";
            String alert = "";
            String phrase = "";
            int len = 0;
            try {
                JSONObject st = new JSONObject(value);
                confirm = st.optBoolean("confirm");
                btn = st.optBoolean("btn");
                url = st.optString("url", "");
                alert = st.optString("alert", "");
                phrase = st.optString("phrase", "");
                len = st.optInt("len", 0);
            } catch (Throwable ignored) {}

            if (confirm) {
                enterConfirm();
                return;
            }
            String currentUid = readUid();
            if (!currentUid.isEmpty()) {
                land(currentUid, EV_LANDED, "landed");
                return;
            }

            long now = System.currentTimeMillis();
            String error = !phrase.isEmpty() ? phrase : alert;
            if (!error.isEmpty()) {
                boolean server = isServerError(error);
                boolean form = isFormError(error);
                if (server || !form) {
                    if (isRetryableReject(error) && softRejects < 2 && now - submitAt > 1200L) {
                        // "Please try again" is often a transient flag, not a
                        // dead domain: refire the same form after a beat.
                        softRejects++;
                        log("soft reject · " + error + " · retrying in-lane");
                        stage("retrying");
                        submitTries = 0;
                        submitMode = 0;
                        state = S_SUBMIT;
                        schedule(2200 + (long) (Math.random() * 2600));
                        return;
                    }
                    log("reject url · " + url);
                    fail("signup rejected · " + error);
                    return;
                }
                if (btn && recoverCount < 3 && now - submitAt > 700L) {
                    recoverCount++;
                    log("form error · " + error + " · refilling");
                    stage("refilling");
                    submitTries = 0;
                    submitMode = 0;
                    disabledTries = 0;
                    comboIndex = 0;
                    comboRetries = 0;
                    comboRounds = 0;
                    fillTries = 0;
                    state = S_FILL;
                    schedule(350);
                    return;
                }
                fail("signup rejected · " + error);
                return;
            }

            boolean urlChanged = !url.equals(lastStateUrl);
            boolean lenChanged = lastStateLen < 0 || Math.abs(len - lastStateLen) > 25;
            boolean btnChanged = lastStateLen >= 0 && btn != lastStateBtn;
            if (urlChanged || lenChanged || btnChanged) {
                lastStateUrl = url;
                lastStateLen = len;
                lastStateBtn = btn;
                submitChangedAt = now;
            }

            if (now - submitChangedAt > 9500L) {
                if (btn) {
                    if (submitTries >= 5) {
                        fail("signup did not advance");
                        return;
                    }
                    log("no advance yet · retrying submit");
                    state = S_SUBMIT;
                    schedule(120);
                    return;
                }
                if (now - submitChangedAt > 18000L) {
                    fail("signup did not advance");
                    return;
                }
            }
            if (now - submitStartedAt > 110000L) {
                fail("signup did not advance");
                return;
            }
            schedule(300);
        });
    }

    private boolean isRetryableReject(String text) {
        if (text == null) return false;
        String e = text.toLowerCase(Locale.ROOT);
        return e.contains("error occurred during your registration")
                || e.contains("please try again")
                || e.contains("try again later");
    }

    private boolean isServerError(String text) {
        if (text == null || text.isEmpty()) return false;
        String e = text.toLowerCase(Locale.ROOT);
        return e.contains("incorrect") || e.contains("wrong code") || e.contains("invalid code")
                || e.contains("already in use") || e.contains("too many")
                || e.contains("something went wrong") || e.contains("try again later")
                || e.contains("error occurred during") || e.contains("during your registration")
                || e.contains("couldn't") || e.contains("could not")
                || e.contains("blocked") || e.contains("not allowed") || e.contains("unsupported");
    }

    private boolean isFormError(String text) {
        if (text == null || text.isEmpty()) return false;
        String e = text.toLowerCase(Locale.ROOT);
        if (isServerError(e)) return false;
        return e.contains("please") || e.contains("required") || e.contains("valid")
                || e.contains("choose") || e.contains("select") || e.contains("must")
                || e.contains("enter") || e.contains("birthday") || e.contains("gender")
                || e.contains("name") || e.contains("password") || e.contains("email")
                || e.contains("character") || e.contains("at least");
    }

    private void enterConfirm() {
        if (confirmReported) {
            schedule(300);
            return;
        }
        confirmReported = true;
        confirmAt = System.currentTimeMillis();
        resendAt = confirmAt + 18000L;
        resendCount = 0;
        stage("confirm page");
        NativeEngine.laneEvent(lane, EV_CONFIRM, readUid() + "|" + readCookies());
        log(EngineBridge.phoneMode()
                ? "confirmation page reached · number mode · landing account"
                : "confirmation page reached · waiting for otp");
        state = S_CONFIRM_WAIT;
        schedule(250);
    }

    private void tickConfirmWait() {
        if (System.currentTimeMillis() - confirmAt > 360000L) {
            fail("confirmation timed out");
            return;
        }
        String code = pendingCode;
        if (code == null || code.isEmpty()) {
            long now = System.currentTimeMillis();
            if (resendCount < 4 && now >= resendAt) {
                resendAt = now + 32000L;
                js(RESEND_CODE_JS, value -> {
                    if ("ok".equals(value)) {
                        resendCount++;
                        log("resend requested · " + resendCount);
                    }
                });
            }
            schedule(250);
            return;
        }
        pendingCode = null;
        activeCode = code;
        codeAttempts++;
        js(FILL_CODE_JS.replace("CODE", JSONObject.quote(code)), value -> {
            if (destroyed || state != S_CONFIRM_WAIT) return;
            if ("missing".equals(value)) {
                log("code field not found, retrying");
                pendingCode = code;
                schedule(600);
                return;
            }
            codeAt = System.currentTimeMillis();
            stage("code entered");
            state = S_CODE_WAIT;
            schedule(400);
        });
    }

    private void tickCodeWait() {
        String currentUid = readUid();
        if (!currentUid.isEmpty()) {
            js(PAGE_STATE_JS, value -> {
                if (destroyed || state != S_CODE_WAIT) return;
                boolean confirm = false;
                try {
                    confirm = new JSONObject(value).optBoolean("confirm");
                } catch (Throwable ignored) {}
                if (!confirm) {
                    land(currentUid, EV_CONFIRMED, "confirmed");
                } else if (System.currentTimeMillis() - codeAt > 40000L) {
                    fail("confirmation did not complete");
                } else {
                    schedule(600);
                }
            });
            return;
        }
        js(PAGE_STATE_JS, value -> {
            if (destroyed || state != S_CODE_WAIT) return;
            String error = "";
            boolean confirm = true;
            try {
                JSONObject st = new JSONObject(value);
                error = st.optString("alert", "");
                if (error.isEmpty()) error = st.optString("phrase", "");
                confirm = st.optBoolean("confirm");
            } catch (Throwable ignored) {}
            if (!error.isEmpty() && (error.contains("incorrect") || error.contains("invalid")
                    || error.contains("wrong"))) {
                if (codeAttempts < 3 && !activeCode.isEmpty()) {
                    log("code rejected · " + error + " · retrying");
                    pendingCode = activeCode;
                    state = S_CONFIRM_WAIT;
                    schedule(500);
                } else {
                    fail("code rejected · " + error);
                }
                return;
            }
            long elapsed = System.currentTimeMillis() - codeAt;
            if (elapsed > 40000L) {
                if (!confirm) {
                    String lateUid = readUid();
                    if (!lateUid.isEmpty()) {
                        land(lateUid, EV_UNCONFIRMED, "unconfirmed");
                    } else {
                        fail("confirmation did not complete");
                    }
                } else if (codeAttempts < 3 && !activeCode.isEmpty()) {
                    log("confirmation slow · re-entering code");
                    pendingCode = activeCode;
                    state = S_CONFIRM_WAIT;
                    schedule(500);
                } else {
                    fail("confirmation did not complete");
                }
                return;
            }
            schedule(350);
        });
    }

    private void land(String uidValue, int type, String label) {
        if (pfpEnabled && !pfpRan && web != null && !destroyed) {
            pfpRan = true;
            pendingUid = uidValue;
            pendingType = type;
            pendingLabel = label;
            pfpStep = 0;
            pfpAt = System.currentTimeMillis();
            stage("pfp");
            log("account ready · setting profile photo");
            RandomImage.fetchAsync(context, gender, (file, base64) -> {
                pfpFile = file;
                pfpBase64 = base64 == null ? "" : base64;
                pfpFetchDone = true;
                if (file == null) log("pfp · no image source");
            });
            try {
                web.loadUrl(PFP_PROFILE_URL);
            } catch (Throwable ignored) {}
            state = S_PFP;
            schedule(1000);
            return;
        }
        finishLand(uidValue, type, label);
    }

    private void tickPfp() {
        if (System.currentTimeMillis() - pfpAt > PFP_BUDGET_MS) {
            log("pfp · budget spent · keeping account");
            finishLand(pendingUid, pendingType, pendingLabel);
            return;
        }
        if (!pfpFetchDone) {
            schedule(350);
            return;
        }
        switch (pfpStep) {
            case 0:
                js(PFP_TRIGGER_JS, value -> {
                    log("pfp · trigger " + value);
                    boolean opened = value != null
                            && (value.startsWith("clicked") || value.equals("input"));
                    pfpTries++;
                    if (opened || pfpTries >= 4) {
                        pfpStep = 1;
                        schedule(opened ? 1500 : 300);
                    } else {
                        schedule(1200);
                    }
                });
                break;
            case 1:
                if (pfpBase64.isEmpty()) {
                    pfpStep = 3;
                    schedule(200);
                    return;
                }
                js(PFP_SET_JS.replace("B64", JSONObject.quote(pfpBase64)), value -> {
                    log("pfp · upload " + value);
                    pfpStep = 2;
                    schedule(2000);
                });
                break;
            case 2:
                js(PFP_SAVE_JS, value -> {
                    log("pfp · save " + value);
                    pfpSaveTries++;
                    if ("saved".equals(value) || pfpSaveTries >= 2) {
                        pfpStep = 3;
                        schedule(700);
                    } else {
                        schedule(900);
                    }
                });
                break;
            default:
                finishLand(pendingUid, pendingType, pendingLabel);
                break;
        }
    }

    private void finishLand(String uidValue, int type, String label) {
        uid = uidValue;
        cookieHeader = readCookies();
        stage(label);
        log(label + " · uid " + uidValue);
        NativeEngine.laneEvent(lane, type, uidValue + "|" + cookieHeader);
        state = S_DONE;
        if (listener != null) listener.onLaneFinished(lane);
    }

    private void fail(String reason) {
        if (destroyed) return;
        state = S_DONE;
        stage("failed");
        log("failed · " + reason);
        NativeEngine.laneEvent(lane, EV_FAILED, reason);
        if (listener != null) listener.onLaneFinished(lane);
    }

    private String readUid() {
        String all = readCookies();
        if (all.isEmpty()) return "";
        for (String part : all.split(";")) {
            String[] pair = part.trim().split("=", 2);
            if (pair.length == 2 && "c_user".equals(pair[0])) return pair[1];
        }
        return "";
    }

    private String readCookies() {
        if (cookies == null) return "";
        StringBuilder all = new StringBuilder();
        for (String url : new String[]{"https://www.facebook.com", "https://m.facebook.com"}) {
            try {
                String value = cookies.getCookie(url);
                if (value != null && !value.isEmpty() && all.indexOf(value) < 0) {
                    if (all.length() > 0) all.append("; ");
                    all.append(value);
                }
            } catch (Throwable ignored) {}
        }
        return all.toString();
    }

    private void stage(String text) {
        EngineBridge.stage(lane, text);
    }

    private void log(String message) {
        EngineBridge.log(lane, message);
    }

    private void js(String script, Callback callback) {
        if (web == null || destroyed) return;
        final boolean[] settled = {false};
        final Runnable watchdog = () -> {
            if (settled[0]) return;
            settled[0] = true;
            if (!destroyed && callback != null) {
                try { callback.onResult(""); } catch (Throwable ignored) {}
            }
        };
        handler.postDelayed(watchdog, 4500);
        try {
            web.evaluateJavascript(script, value -> {
                if (settled[0]) return;
                settled[0] = true;
                handler.removeCallbacks(watchdog);
                if (callback != null) callback.onResult(decode(value));
            });
        } catch (Throwable error) {
            if (!settled[0]) {
                settled[0] = true;
                handler.removeCallbacks(watchdog);
                if (callback != null) callback.onResult("");
            }
        }
    }

    private static String decode(String value) {
        if (value == null || "null".equals(value)) return "";
        try {
            Object parsed = new JSONTokener(value).nextValue();
            return parsed == null ? "" : String.valueOf(parsed);
        } catch (Throwable ignored) {
            return value;
        }
    }

    private interface Callback {
        void onResult(String value);
    }
}
