//! LiteForge native engine.
//!
//! The Android Java layer talks to this crate through the
//! `Java_com_veqxoo_liteforge_NativeEngine_*` JNI symbols and the
//! `EngineBridge` callbacks. Everything between those two edges lives here:
//! identity generation, mailbox providers, OTP polling, phone number pools,
//! lane orchestration and accounting.

pub mod engine;
pub mod host;
pub mod identity;
pub mod jni_bridge;
pub mod json;
pub mod mailbox;
pub mod number_data;
pub mod number_pool;
pub mod rng;
pub mod text;
