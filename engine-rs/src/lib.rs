//! LiteForge native engine, ported from C++ to Rust.
//!
//! The Android Java layer talks to this crate through the same JNI symbols
//! (`Java_com_veqxoo_liteforge_NativeEngine_*`) the C++ engine exported, and
//! the same `EngineBridge` callbacks come back out. Everything between those
//! two edges lives here: identity generation, mailbox providers, OTP polling,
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
