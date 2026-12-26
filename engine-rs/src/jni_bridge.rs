//! JNI surface: identical symbols and callbacks to the C++ engine, so the
//! Java layer (EngineBridge / NativeEngine) links against this library
//! without a single Java change.

use std::ffi::c_void;
use std::sync::{Arc, OnceLock};

use jni::objects::{GlobalRef, JClass, JString, JValue, JValueOwned};
use jni::sys::{jint, jstring, JNI_ERR, JNI_VERSION_1_6};
use jni::{JNIEnv, JavaVM};

use crate::engine::Engine;
use crate::host::Host;
use crate::identity::Identity;

const HTTP_SIG: &str = "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;";
const SPAWN_SIG: &str = "(ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V";
const INT_STRING_SIG: &str = "(ILjava/lang/String;)V";
const ACCOUNT_SIG: &str = "(Ljava/lang/String;)V";

static ENGINE: OnceLock<Arc<Engine>> = OnceLock::new();

struct AndroidHost {
    vm: JavaVM,
    bridge: GlobalRef,
}

impl AndroidHost {
    fn with_env<R>(&self, f: impl FnOnce(&mut JNIEnv) -> R) -> Option<R> {
        let mut guard = self.vm.attach_current_thread().ok()?;
        Some(f(&mut guard))
    }

    fn http_call(&self, method: &str, url: &str, body: &str, bearer: &str) -> String {
        let outcome = self.with_env(|env| {
            let (Ok(jm), Ok(ju), Ok(jb), Ok(jbe)) = (
                env.new_string(method),
                env.new_string(url),
                env.new_string(body),
                env.new_string(bearer),
            ) else {
                return "0\njvm missing".to_string();
            };
            let args = [
                JValue::Object(&jm),
                JValue::Object(&ju),
                JValue::Object(&jb),
                JValue::Object(&jbe),
            ];
            match env.call_static_method(&self.bridge, "http", HTTP_SIG, &args) {
                Ok(JValueOwned::Object(obj)) => {
                    let text: JString = obj.into();
                    let result = match env.get_string(&text) {
                        Ok(text) => text.into(),
                        Err(_) => "0\njava exception".to_string(),
                    };
                    result
                }
                Ok(_) => "0\njava exception".to_string(),
                Err(_) => {
                    let _ = env.exception_clear();
                    "0\njava exception".to_string()
                }
            }
        });
        outcome.unwrap_or_else(|| "0\njvm missing".to_string())
    }

    fn call_static_bool(&self, name: &str, sig: &str) -> bool {
        self.with_env(|env| match env.call_static_method(&self.bridge, name, sig, &[]) {
            Ok(JValueOwned::Bool(value)) => value != 0,
            Ok(_) => false,
            Err(_) => {
                let _ = env.exception_clear();
                false
            }
        })
        .unwrap_or(false)
    }

    fn call_static_string(&self, name: &str, sig: &str) -> String {
        self.with_env(|env| match env.call_static_method(&self.bridge, name, sig, &[]) {
            Ok(JValueOwned::Object(obj)) => {
                let text: JString = obj.into();
                let result = match env.get_string(&text) {
                    Ok(value) => value.into(),
                    Err(_) => String::new(),
                };
                result
            }
            Ok(_) => String::new(),
            Err(_) => {
                let _ = env.exception_clear();
                String::new()
            }
        })
        .unwrap_or_default()
    }

    /// Calls a static void method with an optional leading lane int and string args.
    fn call_void(&self, name: &str, sig: &str, lane: Option<i32>, strings: &[&str]) {
        self.with_env(|env| {
            let mut owned = Vec::with_capacity(strings.len());
            for value in strings {
                match env.new_string(*value) {
                    Ok(text) => owned.push(text),
                    Err(_) => return,
                }
            }
            let mut args: Vec<JValue> = Vec::with_capacity(strings.len() + 1);
            if let Some(lane) = lane {
                args.push(JValue::Int(lane));
            }
            for text in &owned {
                args.push(JValue::Object(text));
            }
            if env.call_static_method(&self.bridge, name, sig, &args).is_err() {
                let _ = env.exception_clear();
            }
        });
    }
}

impl Host for AndroidHost {
    fn http(&self, method: &str, url: &str, body: &str, bearer: &str) -> String {
        self.http_call(method, url, body, bearer)
    }

    fn log(&self, lane: i32, message: &str) {
        self.call_void("log", INT_STRING_SIG, Some(lane), &[message]);
    }

    fn stage(&self, lane: i32, stage: &str) {
        self.call_void("stage", INT_STRING_SIG, Some(lane), &[stage]);
    }

    fn spawn_lane(&self, lane: i32, identity: &Identity, email: &str) {
        let day = identity.day.to_string();
        let month = crate::identity::MONTHS[(identity.month - 1) as usize];
        let year = identity.year.to_string();
        self.call_void(
            "spawnLane",
            SPAWN_SIG,
            Some(lane),
            &[
                &identity.first,
                &identity.last,
                email,
                &identity.password,
                &day,
                month,
                &year,
                &identity.gender,
            ],
        );
    }

    fn stop_lane(&self, lane: i32) {
        self.call_void("stopLane", "(I)V", Some(lane), &[]);
    }

    fn enter_code(&self, lane: i32, code: &str) {
        self.call_void("enterCode", INT_STRING_SIG, Some(lane), &[code]);
    }

    fn account(&self, json: &str) {
        self.call_void("account", ACCOUNT_SIG, None, &[json]);
    }

    fn finished(&self) {
        self.call_void("finished", "()V", None, &[]);
    }

    fn save_lane(&self, lane: i32) {
        self.call_void("saveLane", "(I)V", Some(lane), &[]);
    }

    fn phone_mode(&self) -> bool {
        self.call_static_bool("phoneMode", "()Z")
    }

    fn number_state_path(&self) -> String {
        self.call_static_string("numberStatePath", "()Ljava/lang/String;")
    }

    fn number_list_path(&self) -> String {
        self.call_static_string("numberListPath", "()Ljava/lang/String;")
    }
}

#[no_mangle]
pub extern "system" fn JNI_OnLoad(vm: JavaVM, _reserved: *mut c_void) -> jint {
    let bridge = {
        let mut env = match vm.get_env() {
            Ok(env) => env,
            Err(_) => return JNI_ERR,
        };
        let class = match env.find_class("com/veqxoo/liteforge/EngineBridge") {
            Ok(class) => class,
            Err(_) => {
                let _ = env.exception_clear();
                return JNI_VERSION_1_6;
            }
        };
        match env.new_global_ref(class) {
            Ok(bridge) => bridge,
            Err(_) => return JNI_VERSION_1_6,
        }
    };
    let host = Arc::new(AndroidHost { vm, bridge });
    let _ = ENGINE.set(Engine::new(host));
    JNI_VERSION_1_6
}

#[no_mangle]
pub extern "system" fn Java_com_veqxoo_liteforge_NativeEngine_start<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    workers: jint,
    target: jint,
    otp_seconds: jint,
    fixed_password: JString<'local>,
) -> jint {
    let password: String = match env.get_string(&fixed_password) {
        Ok(text) => text.into(),
        Err(_) => String::new(),
    };
    match ENGINE.get() {
        Some(engine) => engine.start(workers, target, otp_seconds, &password),
        None => -1,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_veqxoo_liteforge_NativeEngine_stop<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) {
    if let Some(engine) = ENGINE.get() {
        engine.stop();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_veqxoo_liteforge_NativeEngine_stats<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    let stats = match ENGINE.get() {
        Some(engine) => engine.stats(),
        None => "{}".to_string(),
    };
    match env.new_string(stats) {
        Ok(text) => text.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_veqxoo_liteforge_NativeEngine_laneEvent<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    lane: jint,
    kind: jint,
    data: JString<'local>,
) {
    let data: String = match env.get_string(&data) {
        Ok(text) => text.into(),
        Err(_) => return,
    };
    if let Some(engine) = ENGINE.get() {
        engine.lane_event(lane, kind, &data);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_veqxoo_liteforge_NativeEngine_shutdown<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) {
    if let Some(engine) = ENGINE.get() {
        engine.shutdown();
    }
}
