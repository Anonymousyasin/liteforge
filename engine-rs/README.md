# LiteForge engine · Rust

Complete Rust port of the native engine that used to live in
`app/src/main/cpp/engine.cpp`. The Android Java layer keeps working
unchanged: the crate exports the same JNI symbols
(`Java_com_veqxoo_liteforge_NativeEngine_*`), loads as the same library name
(`libliteforge.so`) and calls back into `EngineBridge` with the same methods.

## What lives here

| Module | Ported from | Responsibility |
|---|---|---|
| `engine.rs` | `workerLoop`, `waitEvent`, `recordAccount`, `stats` | run orchestration, lane events, accounting |
| `mailbox.rs` | `createMailbox`, `pollCode`, domain parsing | disposable mailboxes and OTP polling |
| `identity.rs` | `makeIdentity`, name pools | signup identity generation |
| `text.rs` | `codeFromText`, `htmlToText`, `extractCode` | OTP extraction from mail payloads |
| `json.rs` | `jsonValue`, `jsonStringField`, `jsonUnescape` | tiny JSON scanning helpers |
| `rng.rs` | `rnd`, `randomLogin`, `randomPassword`, `randomTwofaSecret` | xorshift64* PRNG |
| `host.rs` | `EnvGuard` callbacks | trait the JNI layer implements |
| `jni_bridge.rs` | `JNI_OnLoad` + the five exports | Android glue |

## Mailbox providers

grabmail.io is the only provider. Verified against real Facebook signups through
Chromium with the same harness: grabmail direct addresses landed 10/10
(mixozia.com 5, linqmail.com 4, grabmail.io 1), temp-mail.io landed 6/10 in the
matching 10-account run, and the per-address `@uvorion.com` alias was refused 0/1.
The engine picks a random 12-character login on one of the three public domains
(`mixozia.com`, `linqmail.com`, `grabmail.io`) — no signup or key, an address is
live on first delivery — then polls `GET https://grabmail.io/api/v1/mailbox` and
reads each new message via `/api/v1/message/{id}`. Reads are paced at 1100 ms
globally to stay under grabmail's 60/min per-IP and 1/s per-address limits, and
`mailProvider` is saved as `grabmail.io`. No other mail provider is used.

## Build

```sh
# host checks and unit tests (no Android toolchain needed)
cargo test
cargo clippy --all-targets

# Android library (needs rustup targets + cargo-ndk + NDK)
rustup target add aarch64-linux-android armv7-linux-androideabi
cargo install cargo-ndk
cargo ndk -t arm64-v8a -t armeabi-v7a -o app/src/main/jniLibs build --release
```

To actually ship it, replace the CMake block in `app/build.gradle` with the
`jniLibs` output above and drop `externalNativeBuild { cmake { ... } }` (plus
the `ndkVersion`/`cmake` arguments); the Java side needs no changes because
the symbols and library name are identical. Keep the C++ tree until the Rust
library is verified on device.

## Notes

- Every provider call goes through `Host::http`, which on Android is
  `EngineBridge.http` (Java `HttpURLConnection`), exactly like the C++ engine.
- `cargo test` covers JSON scanning, OTP extraction, identity ranges and
  provider payload parsing; the JNI file compiles on the host too, so
  `cargo check` verifies the whole crate without an NDK.
