package com.veqxoo.liteforge;

import android.annotation.SuppressLint;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.Profile;
import androidx.webkit.WebViewCompat;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.util.Locale;

@SuppressLint("SetJavaScriptEnabled")
public final class LiteLane {

    public interface Listener {
        void onLaneFinished(int lane);
    }

    public static final int EV_FORM_READY = 1;
    public static final int EV_SUBMITTED = 2;
    public static final int EV_CONFIRM = 3;
    public static final int EV_LANDED = 4;
    public static final int EV_CONFIRMED = 5;
    public static final int EV_UNCONFIRMED = 6;
    public static final int EV_FAILED = 7;

    private static final String REG_URL = "https://m.facebook.com/reg/";
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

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
    private static final int S_ENROLL = 12;

    private static final String ACCOUNTS_CENTER_URL =
            "https://accountscenter.facebook.com/password_and_security/two_factor";

    private static final String[] COMBO_LABELS = {
            "Select day", "Select month", "Select year", "Gender"
    };

    private static final String FORM_READY_JS =
            "(function(){var e=document.querySelector('input[autocomplete=\"given-name\"]');"
                    + "return (e&&document.readyState==='complete')?'1':'0';})()";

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

    // Reads the accounts center two-factor page: what inputs/links it shows, FB's
    // authenticator setup key when revealed, and whether enrollment already landed.
    private static final String ENROLL_SCAN_JS =
            "(function(){"
                    + "var vis=function(e){return !!e&&!!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var norm=function(t){return String(t||'').replace(/\\s+/g,' ').trim();};"
                    + "var body=document.body?(document.body.innerText||document.body.textContent||''):'';"
                    + "var lb=body.toLowerCase();"
                    + "var href=location.href;"
                    + "var lh=href.toLowerCase();"
                    + "var out={url:href,title:document.title,checkpoint:lh.indexOf('checkpoint')>=0,password:false,code:false,key:'',success:false,error:'',app:false,add:false,manual:false,next:false};"
                    + "out.password=[].slice.call(document.querySelectorAll('input[type=password]')).filter(vis).length>0;"
                    + "var codeEls=[].slice.call(document.querySelectorAll('input[autocomplete=\"one-time-code\"],input[name*=\"code\" i],input[id*=\"code\" i],input[aria-label*=\"code\" i],input[placeholder*=\"code\" i]')).filter(vis);"
                    + "var segs=[].slice.call(document.querySelectorAll('input')).filter(function(e){return vis(e)&&e.maxLength===1&&(!e.type||e.type==='tel'||e.type==='number'||e.type==='text');});"
                    + "out.code=codeEls.length>0||segs.length>=4;"
                    + "var exact=function(t){var s=norm(t);if(s.length<16||s.length>48)return '';if(!/^[A-Z2-7]{4}(?:[ \\t-][A-Z2-7]{4}){3,7}$/.test(s))return '';var k=s.replace(/[^A-Z2-7]/g,'');return (k.length>=16&&k.length<=32)?k:'';};"
                    + "var loose=function(t){t=norm(t);if(!t||t.length>90)return '';var m=t.match(/\\b[A-Z2-7]{4}(?:[ -]?[A-Z2-7]{4}){3,7}\\b/);if(!m)return '';var k=m[0].replace(/[^A-Z2-7]/g,'');return (k.length>=16&&k.length<=32)?k:'';};"
                    + "var ins=[].slice.call(document.querySelectorAll('input[readonly],input[disabled],textarea[readonly]')).filter(vis);"
                    + "for(var i=0;i<ins.length&&!out.key;i++){out.key=exact(ins[i].value||'')||loose(ins[i].value||'');}"
                    + "var els=[].slice.call(document.querySelectorAll('code,kbd,samp,pre,div,span,p,td,li,b,strong')).filter(function(e){return vis(e)&&e.children.length===0;});"
                    + "for(var j=0;j<els.length&&!out.key;j++){out.key=exact(els[j].innerText||els[j].textContent||'');}"
                    + "if(!out.key){for(var k=0;k<els.length&&!out.key;k++){out.key=loose(els[k].innerText||els[k].textContent||'');}}"
                    + "if(!out.key){var ms=body.match(/\\b[A-Z2-7]{4}(?:[ -][A-Z2-7]{4}){3,7}\\b/g);if(ms){for(var q=0;q<ms.length;q++){var kk=ms[q].replace(/[^A-Z2-7]/g,'');if(kk.length>=16&&kk.length<=32){out.key=kk;break;}}}}"
                    + "var cb=[].slice.call(document.querySelectorAll('button,[role=button],[role=link],a,span,input[type=button],input[type=submit],[tabindex]')).filter(function(e){return vis(e)&&norm(e.innerText||e.value||e.getAttribute('aria-label')||'').length<80;});"
                    + "var lbl=function(e){return norm(e.innerText||e.value||e.getAttribute('aria-label')||'').toLowerCase();};"
                    + "var any=function(re){return cb.some(function(e){return re.test(lbl(e));});};"
                    + "out.app=any(/authentication app|authenticator app/)||/authentication app|authenticator app/.test(lb);"
                    + "out.manual=any(/can'?t scan|enter (the )?key|enter.*manually|manual|set up without|trouble scanning|need help|another way/);"
                    + "out.add=any(/^(add|set up|turn on|add another|enable|get started)$/);"
                    + "out.next=any(/^(next|continue|done|finish|confirm|verify|save|turn on|got it|submit)$/);"
                    + "var successRe=/two-factor authentication is (now )?(on|turned on|enabled|active)|authentication app (has been|is now|was|successfully) (added|connected|linked|turned on|enabled)|(successfully )?(added|set up|turned on|enabled) (an )?(authentication app|authenticator app)|you'?ve (added|set up|turned on|enabled)[^\\n]{0,60}(authentication app|two-factor|authenticator)|two-factor authentication (has been|is) (turned on|enabled|set up|added)|save your recovery codes|download recovery codes|copy recovery codes|two-factor authentication is complete/;"
                    + "if(!out.checkpoint&&!/add (an )?(authentication|authenticator) app|set up (authentication|authenticator) app|choose how|select a security method|(authentication|authenticator) app is (off|not)/.test(lb)&&successRe.test(lb))out.success=true;"
                    + "var errRe=/(?:code|pin)[^\\n]{0,30}(?:incorrect|invalid|wrong)|(?:incorrect|invalid|wrong)[^\\n]{0,20}(?:code|pin)|something went wrong[^\\n]{0,80}|try again later|we couldn'?t[^\\n]{0,80}|unable to (?:set|add|turn on|verify|confirm)[^\\n]{0,60}|an error occurred[^\\n]{0,60}/;"
                    + "var em=lb.match(errRe);"
                    + "if(em&&(out.code||out.password||out.key))out.error=norm(em[0]);"
                    + "return JSON.stringify(out);"
                    + "})()";

    private static final String ENROLL_CLICK_JS =
            "(function(kind){"
                    + "var vis=function(e){return !!e&&!!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var norm=function(t){return String(t||'').replace(/\\s+/g,' ').trim();};"
                    + "var low=function(t){return norm(t).toLowerCase();};"
                    + "var tOf=function(e){return low(e.innerText||e.value||e.getAttribute('aria-label')||e.getAttribute('title')||'');};"
                    + "var fire=function(e){if(!e)return false;try{e.scrollIntoView({block:'center'});}catch(x){}"
                    + "try{['pointerdown','mousedown','pointerup','mouseup'].forEach(function(t){var C=t.indexOf('pointer')===0?PointerEvent:MouseEvent;e.dispatchEvent(new C(t,{bubbles:true,cancelable:true,view:window,button:0}));});}catch(x){}"
                    + "try{e.click();}catch(x){}return true;};"
                    + "var btns=[].slice.call(document.querySelectorAll('button,[role=button],[role=link],a,input[type=button],input[type=submit],span')).filter(function(e){return vis(e)&&!e.disabled;});"
                    + "var clickBest=function(re,max){var best=null,bl=0;for(var i=0;i<btns.length;i++){var t=tOf(btns[i]);if(!t||t.length>max)continue;if(!re.test(t))continue;if(!best||t.length<bl){best=btns[i];bl=t.length;}}return best&&fire(best)?'ok':'missing';};"
                    + "if(kind==='app'){"
                    + "var row=null,rl=0;var all=[].slice.call(document.querySelectorAll('div,li,tr,section,a,button,[role=button],[role=link]')).filter(vis);"
                    + "for(var i=0;i<all.length;i++){var t=low(all[i].innerText||all[i].getAttribute('aria-label')||'');if(!t||t.length>140)continue;if(!/authentication app|authenticator app/.test(t))continue;if(!row||t.length<rl){row=all[i];rl=t.length;}}"
                    + "if(!row)return 'missing';"
                    + "var cur=row;"
                    + "for(var up=0;up<4&&cur;up++){var bs=[].slice.call(cur.querySelectorAll('button,[role=button],a,input[type=button],input[type=submit]')).filter(vis);"
                    + "if(bs.length===1)return fire(bs[0])?'ok':'missing';"
                    + "if(bs.length>1){var pick=bs.find(function(b){return /^(add|set up|turn on|enable|edit|manage|add another)$/.test(tOf(b));});return fire(pick||bs[bs.length-1])?'ok':'missing';}"
                    + "cur=cur.parentElement;}"
                    + "return fire(row)?'ok':'missing';}"
                    + "if(kind==='manual')return clickBest(/can'?t scan|enter (the )?key|enter.*manually|manual|set up without|trouble scanning|need help|another way/,80);"
                    + "if(kind==='add')return clickBest(/^(add|set up|turn on|add another|enable|get started)$/,24);"
                    + "if(kind==='next')return clickBest(/^(next|continue|done|finish|confirm|verify|save|turn on|got it|submit)$/,24);"
                    + "return 'missing';"
                    + "})(KIND)";

    private static final String ENROLL_FILL_PASSWORD_JS =
            "(function(pw){"
                    + "var vis=function(e){return !!e&&!!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var inputs=[].slice.call(document.querySelectorAll('input[type=password]')).filter(vis);"
                    + "if(!inputs.length)return 'missing';"
                    + "var el=inputs[0];"
                    + "try{el.focus();}catch(e){}"
                    + "try{el.setSelectionRange(0,String(el.value||'').length);}catch(e){}"
                    + "try{el.select();}catch(e){}"
                    + "var done=false;"
                    + "try{done=document.execCommand('insertText',false,pw);}catch(e){}"
                    + "if(!done||el.value!==pw){var d=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value');if(d&&d.set)d.set.call(el,pw);else el.value=pw;"
                    + "try{el.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:pw}));}catch(e){try{el.dispatchEvent(new Event('input',{bubbles:true}));}catch(e2){}}}"
                    + "try{el.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}"
                    + "try{el.blur();}catch(e){}"
                    + "var ok=el.value===pw;"
                    + "var btns=[].slice.call(document.querySelectorAll('button,[role=button],input[type=submit]')).filter(vis);"
                    + "var btn=btns.find(function(b){var t=String((b.innerText||b.value||b.getAttribute('aria-label')||'')).replace(/\\s+/g,' ').trim().toLowerCase();return /^(continue|next|submit|confirm|verify|done|log ?in|enter)$/.test(t);});"
                    + "if(btn){try{btn.click();}catch(e){}return ok?'ok':'typed';}"
                    + "var f=el.form;if(f){try{if(typeof f.requestSubmit==='function')f.requestSubmit();else f.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));return ok?'ok':'typed';}catch(e){}}"
                    + "return ok?'ok':'typed';"
                    + "})(PW)";

    private final MainActivity activity;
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
    private long enrollAt;
    private String enrollUid = "";
    private int enrollType;
    private String enrollLabel = "";
    private String enrollKey = "";
    private int enrollRounds;
    private int enrollCodeTries;
    private boolean enrollCodeSent;
    private boolean enrollAppClicked;
    private long enrollClickAt;
    private long enrollPasswordAt;

    public LiteLane(MainActivity activity, int lane, String first, String last,
                    String email, String password, String day, String month,
                    String year, String gender, Profile profile, String profileName,
                    Listener listener) {
        this.activity = activity;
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
    }

    public WebView getView() {
        return web;
    }

    public void start() {
        web = new WebView(activity);
        web.setBackgroundColor(Color.parseColor("#14110F"));

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setUserAgentString(DESKTOP_UA);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setLoadsImagesAutomatically(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setMediaPlaybackRequiresUserGesture(true);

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
                if (!destroyed) schedule(450);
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
        });

        if (profileName != null) {
            try {
                WebViewCompat.setProfile(web, profileName);
            } catch (Throwable error) {
                log("profile attach failed · " + error.getClass().getSimpleName());
            }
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

    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        state = S_DONE;
        handler.removeCallbacksAndMessages(null);
        if (web != null) {
            try {
                web.stopLoading();
                web.loadUrl("about:blank");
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
            case S_ENROLL:
                tickEnroll();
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
                schedule(700);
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
                    if (fillEmpty >= 6 && blankReloads < 2) {
                        blankReloads++;
                        fillEmpty = 0;
                        fillTries = 0;
                        log("form blank · reloading");
                        stage("opening");
                        state = S_LOADING;
                        if (web != null) web.loadUrl(REG_URL);
                        schedule(1600);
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
                    schedule(450);
                }
                return;
            }
            fillTries = 0;
            fillEmpty = 0;
            verifyRounds = 0;
            comboRounds = 0;
            emptyChecks = 0;
            state = S_TEXT_CHECK;
            schedule(340);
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
                if (emptyChecks >= 4 && blankReloads < 2) {
                    blankReloads++;
                    emptyChecks = 0;
                    fillTries = 0;
                    log("form blank · reloading");
                    stage("opening");
                    state = S_LOADING;
                    if (web != null) web.loadUrl(REG_URL);
                    schedule(1600);
                    return;
                }
            }
            fillTries++;
            if (fillTries > 30) {
                fail("form did not hold values");
            } else {
                state = S_FILL;
                schedule(260);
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
            schedule(80);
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
                schedule(650);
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
                    schedule(650);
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
            schedule(550);
        });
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
            schedule(500);
            return;
        }
        confirmReported = true;
        confirmAt = System.currentTimeMillis();
        resendAt = confirmAt + 18000L;
        resendCount = 0;
        stage("confirm page");
        NativeEngine.laneEvent(lane, EV_CONFIRM, "");
        log("confirmation page reached · waiting for otp");
        state = S_CONFIRM_WAIT;
        schedule(300);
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
            schedule(400);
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
                schedule(800);
                return;
            }
            codeAt = System.currentTimeMillis();
            stage("code entered");
            state = S_CODE_WAIT;
            schedule(700);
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
                    beginEnroll(currentUid, EV_CONFIRMED, "confirmed");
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
                        beginEnroll(lateUid, EV_UNCONFIRMED, "unconfirmed");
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
            schedule(700);
        });
    }

    private void beginEnroll(String uidValue, int type, String label) {
        if (!MainActivity.enrollTwoFactor()) {
            log("2fa · enrollment off");
            land(uidValue, type, label, "");
            return;
        }
        enrollUid = uidValue;
        enrollType = type;
        enrollLabel = label;
        enrollKey = "";
        enrollAt = System.currentTimeMillis();
        enrollRounds = 0;
        enrollCodeTries = 0;
        enrollCodeSent = false;
        enrollAppClicked = false;
        enrollClickAt = 0L;
        enrollPasswordAt = 0L;
        stage("2fa enroll");
        log("2fa · opening accounts center");
        state = S_ENROLL;
        if (web != null) web.loadUrl(ACCOUNTS_CENTER_URL);
        schedule(2400);
    }

    private void tickEnroll() {
        if (System.currentTimeMillis() - enrollAt > 90000L) {
            enrollAbort("timeout");
            return;
        }
        js(ENROLL_SCAN_JS, value -> {
            if (destroyed || state != S_ENROLL) return;
            JSONObject st;
            try {
                st = new JSONObject(value == null ? "{}" : value);
            } catch (Throwable error) {
                schedule(900);
                return;
            }
            long now = System.currentTimeMillis();
            enrollRounds++;
            if (st.optBoolean("checkpoint")) {
                enrollAbort("checkpoint");
                return;
            }
            String key = Totp.normalize(st.optString("key", ""));
            if (Totp.plausible(key) && !key.equals(enrollKey)) {
                enrollKey = key;
                log("2fa · key " + key.substring(0, 4) + "… · " + key.length() + " chars");
            }
            String error = st.optString("error", "");
            if (!error.isEmpty()) {
                if (isCodeError(error)) {
                    if (enrollCodeTries < 2 && Totp.plausible(enrollKey)) {
                        enrollCodeSent = false;
                        log("2fa · code rejected · next window");
                        long wait = Totp.nextWindowAt(now) - now;
                        schedule(Math.max(900L, wait));
                    } else {
                        enrollAbort("code rejected");
                    }
                    return;
                }
                enrollAbort(error.length() > 60 ? error.substring(0, 60) : error);
                return;
            }
            if (st.optBoolean("success")) {
                enrollDone();
                return;
            }
            boolean codeField = st.optBoolean("code");
            if (st.optBoolean("password")) {
                if (now - enrollPasswordAt > 1800L) {
                    enrollPasswordAt = now;
                    log("2fa · password challenge");
                    js(ENROLL_FILL_PASSWORD_JS.replace("PW", JSONObject.quote(password)), out -> {
                        if (destroyed || state != S_ENROLL) return;
                        schedule(1200);
                    });
                    return;
                }
                schedule(600);
                return;
            }
            if (codeField) {
                if (Totp.plausible(enrollKey)) {
                    if (!enrollCodeSent) {
                        String code = Totp.code(enrollKey, now);
                        if (!code.isEmpty()) {
                            enrollCodeSent = true;
                            enrollCodeTries++;
                            log("2fa · code " + code + " · entering");
                            js(FILL_CODE_JS.replace("CODE", JSONObject.quote(code)), out -> {
                                if (destroyed || state != S_ENROLL) return;
                                schedule(1400);
                            });
                            return;
                        }
                    }
                    schedule(900);
                    return;
                }
                if (now - enrollClickAt > 1500L) {
                    enrollClickAt = now;
                    clickEnroll("manual");
                    return;
                }
                schedule(800);
                return;
            }
            if (now - enrollClickAt > 1500L) {
                if (Totp.plausible(enrollKey) && st.optBoolean("next")) {
                    enrollClickAt = now;
                    clickEnroll("next");
                    return;
                }
                if (st.optBoolean("manual") && !Totp.plausible(enrollKey)) {
                    enrollClickAt = now;
                    log("2fa · revealing setup key");
                    clickEnroll("manual");
                    return;
                }
                if (st.optBoolean("app") && !enrollAppClicked) {
                    enrollClickAt = now;
                    enrollAppClicked = true;
                    log("2fa · opening authentication app");
                    clickEnroll("app");
                    return;
                }
                if (st.optBoolean("app") && enrollAppClicked && st.optBoolean("add")) {
                    enrollClickAt = now;
                    log("2fa · add authentication app");
                    clickEnroll("add");
                    return;
                }
            }
            if (enrollRounds == 12 && enrollKey.isEmpty() && !enrollAppClicked) {
                log("2fa · reloading accounts center");
                enrollAppClicked = false;
                if (web != null) web.loadUrl(ACCOUNTS_CENTER_URL);
            }
            schedule(900);
        });
    }

    private void clickEnroll(String kind) {
        js(ENROLL_CLICK_JS.replace("KIND", JSONObject.quote(kind)), value -> {
            if (destroyed || state != S_ENROLL) return;
            schedule("ok".equals(value) ? 1500 : 700);
        });
    }

    private boolean isCodeError(String text) {
        if (text == null) return false;
        String e = text.toLowerCase(Locale.ROOT);
        return e.contains("code") || e.contains("pin");
    }

    private void enrollDone() {
        stage("2fa enrolled");
        log("2fa · enrolled");
        land(enrollUid, enrollType, enrollLabel, enrollKey);
    }

    private void enrollAbort(String reason) {
        log("2fa · not enrolled · " + reason);
        land(enrollUid, enrollType, enrollLabel, "");
    }

    private void land(String uidValue, int type, String label) {
        land(uidValue, type, label, null);
    }

    private void land(String uidValue, int type, String label, String twofaSecret) {
        uid = uidValue;
        cookieHeader = readCookies();
        stage(label);
        log(label + " · uid " + uidValue);
        String payload = uidValue + "|" + cookieHeader;
        if (twofaSecret != null) payload += "|" + twofaSecret;
        NativeEngine.laneEvent(lane, type, payload);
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
