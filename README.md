# Local Agent — offline, on-device Android phone-control agent

A Skydive-style voice/text agent for Android that runs **locally**:
accessibility-tree + intent fast paths first, a local vision/GUI model
only for unknown screens, local speech transcription, encrypted
auto-deleting activity logs, two-step confirmation for risky actions,
and a hard deny-list for banking / password / OTP apps.

## Honest status (read this first)

**The core is not yet proven on a real device.** As of 2026-12-20,
on-device testing on the target phone found voice transcription and
command execution unreliable, well below Skydive-level. Unit tests
passing and a clean compile prove code shape only — never that voice,
accessibility, or model execution work on a phone.

This repository exists to fix that in the open: every change is built
and exercised on a real Android emulator in CI (install, launch,
accessibility service, typed deterministic commands, screenshots)
before it reaches a human tester. Emulator success still does not
prove the target phone (arm64 native libs, HyperOS behaviour, mic
path, thermals) — the device acceptance checklist below is the final
gate, and no feature work resumes until the core passes it.

### Core acceptance checklist (device)

1. Install offline voice (one tap, ~375 MB) → Talk → "open Camera"
   transcribes and opens Camera.
2. "indian restaurants near me" → Maps results.
3. "play Al Jazeera live on youtube" → first result plays.
4. In Settings: "show me where NFC is" → target circled, not tapped.
5. On a menu: "what's the cheapest item on this menu?" → answer.
6. Bubble over another app → Talk → "scroll down"; Stop works.

## Safety model

- Permissions, exactly: `RECORD_AUDIO`, `INTERNET`,
  `ACCESS_NETWORK_STATE`, `SET_ALARM`. CI asserts this set.
- Internet is used **only** for user-tapped model downloads from an
  allow-list of hosts, HTTPS, SHA-256 pinned and verified, logged.
  Everything else works offline / in airplane mode.
- Risky actions (send, delete, pay, install, …) require two-step
  confirmation. Banking, wallet, crypto, password-manager and
  authenticator apps are hard-denied. Screenshots are RAM-only.
- Logs live in a dedicated in-app tab, AES-256-GCM encrypted,
  auto-deleted after a retention period (7 days default), with
  sketchy/unnecessary actions flagged. Nothing is shown after every
  command.
- No build of this app is "100% secure". Accessibility access is
  powerful; review the code before granting it.

## Build

No Gradle. Manual `aapt2 + javac + d8 + zipalign + apksigner`.

```sh
./run-tests.sh   # JVM logic tests, no Android SDK needed
./build.sh       # APK -> build/local-agent-debug.apk
```

Requires JDK 17 and Android SDK platform 35 + build-tools 35
(`ANDROID_HOME` or `~/android-sdk`).

Native executor (arm64): `./build-native.sh` with an Android NDK and a
vendored llama.cpp checkout at `native/llama.cpp` (not committed;
see NOTICE). Without it the APK is rules/tree-only and says so.
Speech runtime jars in `app/libs/` are pinned third-party binaries;
native `.so` files are never committed (see `.gitignore`).

## CI

`.github/workflows/android-ci.yml` on every push/PR:

- JVM logic tests
- APK build + exact-permission assertion
- Android emulator (API 34, x86_64): install, launch, enable the
  accessibility service via adb, drive the real UI with UiAutomator
  dumps (`ci/emulator_smoke.py`): Talk UI present, typed commands
  (scroll / open / stop-clears), model-state honesty (no fake
  ACTIVE/ready for uninstalled models), screenshots + logcat uploaded
  as artifacts.

What CI does **not** prove: arm64 native inference, speech
transcription quality, HyperOS quirks, latency/thermals on hardware.
Those need the device checklist above.

## License

Apache-2.0 for this project's code. Third-party components and model
weights keep their own licenses — see `NOTICE`.
