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
    private static final int S_SUBMIT = 5;
    private static final int S_SUBMIT_WAIT = 6;
    private static final int S_CONFIRM_WAIT = 7;
    private static final int S_CODE_WAIT = 8;
    private static final int S_DONE = 9;

    private static final String[] COMBO_LABELS = {
            "Select day", "Select month", "Select year", "Gender"
    };

    private static final String FORM_READY_JS =
            "(function(){var e=document.querySelector('input[autocomplete=\"given-name\"]');"
                    + "return e?'1':'0';})()";

    private static final String FILL_TEXT_JS =
            "(function(p){"
                    + "var set=function(sel,v){var el=document.querySelector(sel);if(!el)return false;"
                    + "try{el.focus();}catch(e){}"
                    + "var proto=el.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;"
                    + "var d=Object.getOwnPropertyDescriptor(proto,'value');"
                    + "if(d&&d.set)d.set.call(el,v);else el.value=v;"
                    + "try{el.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:v}));}catch(e){el.dispatchEvent(new Event('input',{bubbles:true}));}"
                    + "el.dispatchEvent(new Event('change',{bubbles:true}));"
                    + "try{el.dispatchEvent(new FocusEvent('blur',{bubbles:true}));}catch(e){}"
                    + "return el.value===v;};"
                    + "var out={};"
                    + "out.first=set('input[autocomplete=\"given-name\"]',p.first);"
                    + "out.last=set('input[autocomplete=\"family-name\"]',p.last);"
                    + "out.email=set('input[autocomplete=\"email\"]',p.email);"
                    + "out.password=set('input[autocomplete=\"new-password\"]',p.password);"
                    + "var em=document.querySelector('input[autocomplete=\"email\"]');"
                    + "out.emailValue=em?em.value:'';"
                    + "return JSON.stringify(out);"
                    + "})(PAYLOAD)";

    private static final String OPEN_COMBO_JS =
            "(function(label){"
                    + "var el=document.querySelector('[aria-label=\"'+label+'\"]');"
                    + "if(!el)return '0';"
                    + "var fire=function(t){var C=t.indexOf('pointer')===0?PointerEvent:MouseEvent;"
                    + "el.dispatchEvent(new C(t,{bubbles:true,cancelable:true,view:window,button:0}));};"
                    + "['pointerdown','mousedown','pointerup','mouseup','click'].forEach(fire);"
                    + "return '1';"
                    + "})(LABEL)";

    private static final String PICK_OPTION_JS =
            "(function(want){"
                    + "var norm=function(t){return String(t||'').replace(/\\s+/g,' ').trim().toLowerCase();};"
                    + "var vis=function(e){return !!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var w=norm(want);"
                    + "var opts=[].slice.call(document.querySelectorAll('[role=option]')).filter(vis);"
                    + "var el=opts.find(function(o){return norm(o.innerText)===w;})"
                    + "||opts.find(function(o){return norm(o.innerText).indexOf(w)===0;})"
                    + "||opts.find(function(o){return norm(o.innerText).indexOf(w)>=0;});"
                    + "if(!el)return 'miss';"
                    + "var fire=function(t){var C=t.indexOf('pointer')===0?PointerEvent:MouseEvent;"
                    + "el.dispatchEvent(new C(t,{bubbles:true,cancelable:true,view:window,button:0}));};"
                    + "['pointerdown','mousedown','pointerup','mouseup','click'].forEach(fire);"
                    + "return 'ok';"
                    + "})(WANT)";

    private static final String READ_COMBO_JS =
            "(function(label){"
                    + "var el=document.querySelector('[aria-label=\"'+label+'\"]');"
                    + "if(!el)return '';"
                    + "var lines=(el.innerText||'').split('\\n').map(function(s){return s.trim();}).filter(Boolean);"
                    + "return lines.length?lines[lines.length-1]:'';"
                    + "})(LABEL)";

    private static final String SUBMIT_JS =
            "(function(){"
                    + "var vis=function(e){return !!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var btn=[].slice.call(document.querySelectorAll('[role=button],button')).filter(vis)"
                    + ".find(function(e){return (e.innerText||'').trim().toLowerCase()==='submit';});"
                    + "if(!btn)return 'missing';"
                    + "if(btn.getAttribute('aria-disabled')==='true'||btn.disabled)return 'disabled';"
                    + "btn.scrollIntoView({block:'center'});"
                    + "var fire=function(t){var C=t.indexOf('pointer')===0?PointerEvent:MouseEvent;"
                    + "btn.dispatchEvent(new C(t,{bubbles:true,cancelable:true,view:window,button:0}));};"
                    + "['pointerdown','mousedown','pointerup','mouseup','click'].forEach(fire);"
                    + "try{btn.click();}catch(e){}"
                    + "return 'clicked';"
                    + "})()";

    private static final String PAGE_STATE_JS =
            "(function(){"
                    + "var body=document.body?document.body.innerText:'';"
                    + "var low=body.toLowerCase();"
                    + "var code=!!document.querySelector('input[autocomplete=\"one-time-code\"],input[placeholder*=\"code\" i],input[aria-label*=\"confirmation code\" i],input[name=\"code\"]');"
                    + "var confirm=/confirmation code|confirm your account|confirm email|enter the code/.test(low)"
                    + "||location.href.toLowerCase().indexOf('confirmemail')>=0;"
                    + "var error='';"
                    + "var m=low.match(/(?:incorrect|wrong code|invalid code|already in use|too many|something went wrong|try again later)[^\\n]{0,90}/);"
                    + "if(m)error=m[0];"
                    + "return JSON.stringify({url:location.href,confirm:confirm,code:code,error:error,len:body.length});"
                    + "})()";

    private static final String FILL_CODE_JS =
            "(function(code){"
                    + "var vis=function(e){return !!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);};"
                    + "var sels=['input[autocomplete=\"one-time-code\"]','input[placeholder*=\"confirmation code\" i]',"
                    + "'input[aria-label*=\"confirmation code\" i]','input[placeholder*=\"code\" i]','input[name=\"code\"]',"
                    + "'input[type=\"tel\"]','input[type=\"number\"]','input[type=\"text\"]'];"
                    + "var el=null;"
                    + "for(var i=0;i<sels.length&&!el;i++){var list=[].slice.call(document.querySelectorAll(sels[i])).filter(vis);if(list.length)el=list[0];}"
                    + "if(!el)return 'missing';"
                    + "el.focus();"
                    + "var d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');"
                    + "if(d&&d.set)d.set.call(el,code);else el.value=code;"
                    + "try{el.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:code}));}catch(e){el.dispatchEvent(new Event('input',{bubbles:true}));}"
                    + "el.dispatchEvent(new Event('change',{bubbles:true}));"
                    + "var btn=[].slice.call(document.querySelectorAll('button,[role=button]')).filter(vis)"
                    + ".find(function(b){return /continue|confirm|next|submit/i.test(b.innerText||'');});"
                    + "if(btn){['pointerdown','mousedown','pointerup','mouseup','click'].forEach(function(t){"
                    + "var C=t.indexOf('pointer')===0?PointerEvent:MouseEvent;"
                    + "btn.dispatchEvent(new C(t,{bubbles:true,cancelable:true,view:window,button:0}));});}"
                    + "el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true}));"
                    + "el.dispatchEvent(new KeyboardEvent('keyup',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true}));"
                    + "return 'ok';"
                    + "})(CODE)";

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
    private int submitTries;
    private long submitAt;
    private long submitUrlAt;
    private int submitBodyLen = -1;
    private boolean confirmReported;
    private volatile String pendingCode;
    private long confirmAt;
    private long codeAt;
    private String uid = "";
    private String cookieHeader = "";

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

    private void tickFill() {
        String payload = "{"
                + "\"first\":" + JSONObject.quote(first) + ","
                + "\"last\":" + JSONObject.quote(last) + ","
                + "\"email\":" + JSONObject.quote(email) + ","
                + "\"password\":" + JSONObject.quote(password)
                + "}";
        js(FILL_TEXT_JS.replace("PAYLOAD", payload), value -> {
            boolean ok = false;
            String emailValue = "";
            try {
                JSONObject out = new JSONObject(value);
                ok = out.optBoolean("first") && out.optBoolean("last")
                        && out.optBoolean("email") && out.optBoolean("password");
                emailValue = out.optString("emailValue", "");
            } catch (Throwable ignored) {}
            if (!emailValue.toLowerCase(Locale.ROOT).contains(email.toLowerCase(Locale.ROOT))) {
                fail("email field did not take");
                return;
            }
            if (!ok) log("some text fields were already set");
            stage("filling");
            comboIndex = 0;
            comboRetries = 0;
            state = S_COMBO_OPEN;
            schedule(60);
        });
    }

    private void tickComboOpen() {
        if (comboIndex >= COMBO_LABELS.length) {
            stage("submitting");
            state = S_SUBMIT;
            schedule(80);
            return;
        }
        String label = COMBO_LABELS[comboIndex];
        js(OPEN_COMBO_JS.replace("LABEL", JSONObject.quote(label)), value -> {
            if (!"1".equals(value)) {
                comboRetries++;
                if (comboRetries > 12) {
                    log("combo missing · " + label);
                    nextCombo();
                } else {
                    schedule(250);
                }
                return;
            }
            state = S_COMBO_PICK;
            schedule(380);
        });
    }

    private void tickComboPick() {
        String want = comboValue(comboIndex);
        js(PICK_OPTION_JS.replace("WANT", JSONObject.quote(want)), value -> {
            if ("ok".equals(value)) {
                state = S_COMBO_VERIFY;
                schedule(260);
            } else {
                comboRetries++;
                if (comboRetries >= 3) {
                    log("combo did not pick · " + COMBO_LABELS[comboIndex] + " = " + want);
                    nextCombo();
                } else {
                    state = S_COMBO_OPEN;
                    schedule(200);
                }
            }
        });
    }

    private void tickComboVerify() {
        String want = comboValue(comboIndex);
        String label = COMBO_LABELS[comboIndex];
        js(READ_COMBO_JS.replace("LABEL", JSONObject.quote(label)), value -> {
            String got = value == null ? "" : value.trim();
            if (got.toLowerCase(Locale.ROOT).contains(want.toLowerCase(Locale.ROOT))
                    || want.toLowerCase(Locale.ROOT).contains(got.toLowerCase(Locale.ROOT))
                    && !got.isEmpty()) {
                nextCombo();
            } else {
                comboRetries++;
                if (comboRetries >= 3) {
                    log("combo readback mismatch · " + label + " got '" + got + "'");
                    nextCombo();
                } else {
                    state = S_COMBO_OPEN;
                    schedule(150);
                }
            }
        });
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

    private void tickSubmit() {
        js(SUBMIT_JS, value -> {
            if ("clicked".equals(value)) {
                submitTries++;
                submitAt = System.currentTimeMillis();
                submitUrlAt = 0;
                submitBodyLen = -1;
                stage("submitted");
                NativeEngine.laneEvent(lane, EV_SUBMITTED, "");
                log("submit fired · try " + submitTries);
                state = S_SUBMIT_WAIT;
                schedule(450);
            } else if ("disabled".equals(value)) {
                if (submitTries > 14) {
                    fail("submit stayed disabled");
                } else {
                    schedule(700);
                }
            } else {
                if (System.currentTimeMillis() - startedAt > 240000L) {
                    fail("submit button missing");
                } else {
                    schedule(600);
                }
            }
        });
    }

    private void tickSubmitWait() {
        js(PAGE_STATE_JS, value -> {
            boolean confirm = false;
            String error = "";
            String url = "";
            int len = 0;
            try {
                JSONObject st = new JSONObject(value);
                confirm = st.optBoolean("confirm");
                error = st.optString("error", "");
                url = st.optString("url", "");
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

            if (!error.isEmpty()) {
                fail("signup rejected · " + error);
                return;
            }

            long now = System.currentTimeMillis();
            if (submitUrlAt == 0) {
                submitUrlAt = now;
                submitBodyLen = len;
            }

            boolean changed = len > 0 && submitBodyLen > 0 && Math.abs(len - submitBodyLen) > 60;
            boolean leftReg = !url.toLowerCase(Locale.ROOT).contains("/reg")
                    && !url.toLowerCase(Locale.ROOT).contains("/r.php");

            if (leftReg || changed) {
                submitUrlAt = now;
                submitBodyLen = len;
            }

            long quiet = now - submitUrlAt;
            if (quiet > 9000L && submitTries < 3) {
                log("no advance yet · resubmitting");
                state = S_SUBMIT;
                schedule(150);
                return;
            }
            if (now - submitAt > 130000L) {
                fail("signup did not advance");
                return;
            }
            schedule(500);
        });
    }

    private void enterConfirm() {
        if (confirmReported) {
            schedule(500);
            return;
        }
        confirmReported = true;
        confirmAt = System.currentTimeMillis();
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
            schedule(450);
            return;
        }
        pendingCode = null;
        js(FILL_CODE_JS.replace("CODE", JSONObject.quote(code)), value -> {
            if ("missing".equals(value)) {
                log("code field not found, retrying");
                pendingCode = code;
                schedule(900);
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
                boolean confirm = false;
                try {
                    confirm = new JSONObject(value).optBoolean("confirm");
                } catch (Throwable ignored) {}
                if (!confirm) {
                    land(currentUid, EV_CONFIRMED, "confirmed");
                } else {
                    schedule(600);
                }
            });
            return;
        }
        js(PAGE_STATE_JS, value -> {
            String error = "";
            boolean confirm = true;
            try {
                JSONObject st = new JSONObject(value);
                error = st.optString("error", "");
                confirm = st.optBoolean("confirm");
            } catch (Throwable ignored) {}
            if (!error.isEmpty() && (error.contains("incorrect") || error.contains("invalid")
                    || error.contains("wrong"))) {
                fail("code rejected · " + error);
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
                } else {
                    fail("confirmation did not complete");
                }
                return;
            }
            schedule(700);
        });
    }

    private void land(String uidValue, int type, String label) {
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
        String cookies = readCookies();
        if (cookies.isEmpty()) return "";
        for (String part : cookies.split(";")) {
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
        try {
            web.evaluateJavascript(script, value -> {
                if (callback != null) callback.onResult(decode(value));
            });
        } catch (Throwable error) {
            if (callback != null) callback.onResult("");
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
