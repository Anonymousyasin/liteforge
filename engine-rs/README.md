# LiteForge engine · Rust

Native Rust engine for LiteForge (it replaces the old C++ engine). The Android
Java layer talks to it through the same JNI symbols
(`Java_com_veqxoo_liteforge_NativeEngine_*`), the same library name
(`libliteforge.so`) and the same `EngineBridge` callbacks.

## What lives here

| Module | Responsibility |
|---|---|
| `engine.rs` | run orchestration, lane events, accounting |
| `mailbox.rs` | grabmail.io disposable mailboxes and OTP polling |
| `identity.rs` | signup identity generation |
| `text.rs` | OTP extraction from mail payloads |
| `json.rs` | tiny JSON scanning helpers |
| `rng.rs` | xorshift64* PRNG |
| `number_data.rs` | 245 libphonenumber country mobile patterns |
| `number_pool.rs` | generated or custom-list phone numbers + `number_pool.jsonl` state |
| `host.rs` | trait the JNI layer implements |
| `jni_bridge.rs` | `JNI_OnLoad` + the five JNI exports |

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

## Phone number mode

Phone mode replaces the mailbox with a phone number:

- With no custom list path, every lane generates a format-valid mobile number
  from one of the 245 country patterns in `number_data.rs`.
- With a custom list path (`EngineBridge.numberListPath`, set from the Settings
  number-list field), the engine reads one E.164 number per line (plain text,
  e.g. `+447408702760`; comments/blank lines ignored). Non-empty lists are used
  instead of generated numbers; an unreadable/empty file logs a warning and
  falls back to generated formats.
- Attempts are appended to `number_pool.jsonl` (`number`, `uid`, `pass`,
  `status`, `ts`). A number with a non-empty `uid` (landed account) is skipped
  on later runs; failed numbers (empty `uid`) are retried first. Reaching the
  confirmation page in phone mode counts as landed because phone numbers cannot
  receive the OTP, and the uid/cookies from Java are recorded.

## Build

Run from the repository root:

```sh
# host checks and unit tests (no Android toolchain needed)
cargo test --manifest-path engine-rs/Cargo.toml --locked
cargo clippy --manifest-path engine-rs/Cargo.toml --all-targets --locked

# Android library (rustup targets + NDK clang)
rustup target add aarch64-linux-android armv7-linux-androideabi
NDK="$ANDROID_HOME/ndk/26.1.10909125/toolchains/llvm/prebuilt/linux-x86_64/bin"
CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$NDK/aarch64-linux-android24-clang" \
  cargo build --manifest-path engine-rs/Cargo.toml --release --locked --target aarch64-linux-android
CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$NDK/armv7a-linux-androideabi24-clang" \
  cargo build --manifest-path engine-rs/Cargo.toml --release --locked --target armv7-linux-androideabi
mkdir -p app/src/main/jniLibs/arm64-v8a app/src/main/jniLibs/armeabi-v7a
cp engine-rs/target/aarch64-linux-android/release/libliteforge.so app/src/main/jniLibs/arm64-v8a/
cp engine-rs/target/armv7-linux-androideabi/release/libliteforge.so app/src/main/jniLibs/armeabi-v7a/
```

`app/build.gradle` packages `app/src/main/jniLibs` directly (no CMake /
`externalNativeBuild`); the GitHub build workflow compiles both ABIs into
`jniLibs` before running `gradle assembleDebug`. Prebuilt `arm64-v8a` and
`armeabi-v7a` libraries are committed so local Gradle builds work without a
Rust toolchain.

## Notes

- Every provider call goes through `Host::http`, which on Android is
  `EngineBridge.http` (Java `HttpURLConnection`).
- `cargo test` covers JSON scanning, OTP extraction, identity ranges, number
  pool generation and custom lists, engine phone-mode flows and provider
  payload parsing; the JNI file compiles on the host too, so `cargo check`
  verifies the whole crate without an NDK.
