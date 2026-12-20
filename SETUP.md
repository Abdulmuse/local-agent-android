## Access from anywhere + voice diagnostics + parser fix (20 Dec 2026)

## Voice "hears nothing" fix + Install button on every model (20 Dec 2026)

- **Voice recording rebuilt:** tap Push to talk, speak, tap again to
  stop (max 15s); auto-stop only after real speech + 2.5s silence.
  A **live mic level meter** (bar + bars + seconds, "very quiet"
  warning) shows whether the phone is hearing you. Recording tries
  VOICE_RECOGNITION → MIC → UNPROCESSED → CAMCORDER sources, verifies
  recorder state, counts read errors. Every voice outcome now carries
  capture diagnostics (source, duration, samples, peak, RMS) instead
  of a bare "Didn't catch that" — if the mic delivers silence it says
  so and why. If in-app ASR returns empty, Android's on-device
  recognizer is tried once automatically and both results are
  reported. Works from the floating bubble sheet too. Audio is still
  RAM-only, never stored.
- **Install — one tap on every installable model card** (balanced +
  heavy): 18 of 36 catalog models now have pinned GGUF+mmproj
  downloads (Holo3.1-4B, GUI-Owl-1.5-2B/4B/8B-Think, UI-Voyager-4B,
  GELab-Zero-4B, MAI-UI-2B/8B, UI-Venus-1.5-8B, UI-TARS-1.5-7B,
  Qwen3.5-4B/9B, Qwen3-VL-2B/4B/8B, Deixis-0.8B/4B, Qwen3-ASR-0.6B)
  with progress/pause/cancel/resume, SHA-256 pinned from HuggingFace
  LFS metadata, auto-import. Installing from a card does NOT change
  the active model (tap Set active yourself); speech/grounding
  helpers never replace the GUI model. The other 18 cards show a
  disabled "Not installable here" button with the exact reason
  (license unverified, custom head, LiteRT runtime not bundled,
  system AICore model, unverified architecture, etc.) — never a fake
  button. Downloads remain HTTPS to allow-listed HuggingFace hosts
  only, user-tapped only, logged in Logs.

- **Floating bubble:** with accessibility ON, a draggable ✦ bubble floats
  over other apps and the home screen (AccessibilityService
  `TYPE_ACCESSIBILITY_OVERLAY` — **no SYSTEM_ALERT_WINDOW or any new
  permission**). Tap = compact command sheet over the current app
  (type / 🎤 talk / Stop / Open app); drag = move (position remembered);
  long-press = hide until Local Agent is launched again. Toggle in
  Setup step 5 "Use it from anywhere" (default ON). The bubble auto-hides
  over hard-denied banking/payment/password/OTP apps and inside Local
  Agent itself, is hidden during model screenshots, and never captures
  screen content itself. Commands from the sheet go through the exact
  same gates: two-step confirmation for risky actions (overlay dialogs,
  2s final-button delay, 30s timeout), Strict Mode model confirmations,
  deny-list, encrypted Logs.
- **Quick Settings tile:** Setup step 5 → "Add Quick Settings tile"
  (Android 13+ prompt), or swipe down twice → edit (pencil) → add
  "Local Agent". Tile shows offline/accessibility state; tap opens the
  Agent tab (Setup if accessibility is off) from anywhere.
- **Home-screen widget + shortcuts:** long-press home screen → Widgets →
  Local Agent (Command / 🎤 Voice buttons); long-press the app icon for
  Agent / Voice shortcuts; Setup step 5 can also pin a Voice shortcut.
- **Voice diagnostics:** Agent + Setup step 3 now show live checks —
  microphone permission, Qwen3-ASR GGUF/mmproj imported or not, native
  engine present, Android on-device recognizer available or not (often
  absent on HyperOS; the cloud recognizer is refused), and the last
  voice error in plain language. "Test voice" hears you and executes
  nothing. Granting the microphone now continues straight into listening
  (permission-result callback). If no recognizer exists and Qwen3-ASR
  isn't imported, voice says so clearly with exact files:
  `Qwen3-ASR-0.6B-Q8_0.gguf` (805 MB) +
  `mmproj-Qwen3-ASR-0.6B-Q8_0.gguf` (214 MB) [lighter Q4_K_M 484 MB] via
  Models tab → Qwen3-ASR-0.6B (speech) → Import GGUF + Import mmproj.
  Push-to-talk errors always surface in the Result card — never silent.
- **Open-app parser:** "Open Muse app on my android here, tell it how can
  i access..." now opens Muse and treats "how can i access..." as the
  follow-up instruction instead of swallowing the whole sentence as an
  app name. Filler ("app", "on my android", "here", "please") is stripped,
  the app is matched by installed-label prefix (fuzzy: "whats app" →
  WhatsApp, small typos OK), remainders queue as follow-up steps, and
  unknown apps reply with closest-match suggestions.
- Permissions unchanged: only `RECORD_AUDIO` + `SET_ALARM`, no INTERNET.
  Previous build kept as `local-agent-before-access-voice-parser.apk`.

# Local Agent — secure offline Skydive alternative for a flagship Android phone

A fully local, offline Android phone-control agent. **The app has no
`INTERNET` permission** (verified in the built APK, see below), no analytics,
no crash SDKs, no MCP server, no ADB bridge, no WebView, no cloud endpoints,
and zero third-party dependencies. Nobody can access your device data through
it, because there is physically no network path in the app.

## What works now (v1, this APK)

- **Instant deterministic agent** (rules + accessibility tree + intents, no
  model needed, sub-second): `open <app>`, `tap <text>`, `scroll/swipe`,
  `type <text>` into the focused field, `back/home/recents`, `flashlight
  on/off`, `volume up/down/mute`, `battery`, `time`, `read screen`,
  `set timer/alarm`, `call <number>` (opens dialer — you press call).
  Chain steps with "then". Max 20 steps / 60s, stop button, loop/no-change
  detection.
- **Push-to-talk, fully in-app offline speech** (Phase 3): Qwen3-ASR-0.6B
  GGUF running in the same audited llama.cpp engine (audio mmproj) once
  imported from the Models tab — Arabic + English + 28 more languages,
  auto-detect or fixed EN/AR in Setup, energy-VAD auto-stop, transcript
  shown before execution, voice source recorded in Logs. Audio is RAM-only,
  never stored. Until the speech model is imported, push-to-talk falls back
  to Android's *on-device* recognizer only (cloud path never used; that
  recognizer is a system service we can't audit). No wake word /
  always-listening (battery + privacy). Optional spoken results via
  Android TTS (off by default; offline only if its voice data is present).
- **Safety in code, not in a model:** hard-deny banking/payment/wallet/
  crypto/password-manager/OTP/authenticator apps and password fields;
  tap-to-confirm (never voice-only) for send/post/call/pay/buy/delete/
  install/share-type actions; screen text treated as untrusted data with
  prompt-injection flagging; action allow-list validation for future model
  output.
- **Dedicated Logs tab only** — logs never pop up after a command. Per
  session: time, command (OTP/numbers/emails redacted), apps visited, every
  action in plain language with target/result/latency/rule-vs-model source,
  confirmations, ⚠ sketchy/unnecessary-action flags with reasons, outcome.
  Encrypted at rest (AES-256-GCM, Android Keystore key), no screenshots
  stored, retention 1/3/7/14/30 days (default 7) auto-deleted on launch +
  after each session + daily alarm, optional biometric/PIN gate.
- **Models tab = a pool to choose from.** Balanced speed/intelligence models
  (0.8–4.5B effective) first; heavy 8B+ collapsed. Every card shows base
  family (Google Gemma/Gemini, Qwen, Qwen-based fine-tune, other),
  INTELLIGENCE (benchmark + publisher-reported; AndroidWorld % for GUI
  agents, MMMU-Pro for general VLMs — not comparable across benchmarks),
  SPEED (tok/s, TTFT, s/step; estimate unless a device is named — nothing
  is device-measured yet), HARDWARE (download GB, resident RAM, thermal tier),
  license, source link, best-three category rank badges (Intelligence-GUI,
  Intelligence-general, Speed, Lowest-hardware, Balance, Grounding,
  Voice/audio, Arabic, Clean-license), and the transparent balance formula
  with its inputs. Sort by Balanced/Fastest/Smartest/Lightest/Grounding/
  Arabic/Clean-license. Import via file picker with SHA-256 pinning, set
  active, delete.
- **Quick Settings tile** for one-tap access. Idle cost ~0: no foreground
  service, no wake word, no model resident.

## Why no in-app model download?

In-app download + no-`INTERNET` is impossible in one app on stock Android.
Keeping the offline guarantee means: Models tab → "Open source page" (your
browser downloads the GGUF + mmproj) → "Import GGUF" (file picker, SHA-256
computed and pinned; a changed hash on re-import is flagged). A separate
downloader flavor could be built later, but it must never be merged into
this app.

## Model recommendation (16GB the target phone)

Sico-GUI is mid-pack, **not** the default. Balanced default profile:
**Holo3.1-4B Q4_0** (Apache-2.0, AndroidWorld ~71–72 publisher-reported).
Alternatives in the pool: GUI-Owl-1.5-4B (MIT, 69.8), GUI-Owl-1.5-2B
(fastest usable, 67.9), PhoneBuddy-4B (83.2 claimed but **license
unverified — do not ship** until checked; real-phone 45.3%, cross-app 18%),
UI-Voyager (81.0 but trained on expanded AndroidWorld — contamination flag),
GELab-Zero-4B (63.9 Pass@1), Deixis-0.8B grounding helper (official GGUF),
Qwen3.5-4B / Gemma 4 E4B for screen Q&A and Arabic, Gemma 4 E2B/E4B/12B,
Gemini Nano via AICore (system model, availability varies, not a GUI agent),
Gemma 3n legacy, plus the full secondary list. All scores are
publisher-reported server numbers, not phone-Q4 results; expect lower
on-device success, especially in Arabic UIs (unmeasured for GUI fine-tunes).

## What does NOT work yet (honest)

- **Vision-model inference is not integrated.** Unknown screens/commands say
  "Needs model" instead of faking it. The pluggable `LocalModelEngine`
  interface, per-family `ModelAdapter`s (generic JSON, XML tool-call,
  Deixis JSON; Sico/custom-head documented), model import + hash pinning,
  and the safety/log pipeline around model actions are in place.
- No wake word, no always-listening, no screenshot capture
  (`canTakeScreenshot=false` in v1 by design).
- Not tested on a real the target phone / HyperOS — built and unit-tested in a
  Linux VM only. HyperOS may kill the accessibility service; see SETUP.

## Model phase — exact integration steps

1. Vendor llama.cpp (pinned commit) as a CMake/JNI module, arm64-v8a,
   ggml-hexagon + Vulkan/CPU backends. Prefer Q4_0 weights for Hexagon,
   Q4_K_M for CPU/GPU; mmproj Q8; context 4–8k; screenshot ≤1080px wide;
   temp 0; grammar-constrained action output; max ~80 decode tokens/step.
2. Implement `LocalModelEngine` over llama.cpp `libmtmd`: lazy-load on first
   unknown-screen step, unload after 60–120s idle, pause on thermal status.
3. Enable `canTakeScreenshot=true` only then, behind the sensitive-app
   deny-list + password-node check; never store screenshots.
4. Per model: pin chat template + system prompt from its repo, select its
   adapter, validate output through `ModelAdapter.validate` + `Safety`
   before executing; log source as "model:<id>".
5. sherpa-onnx AAR (pinned, hash-checked) for streaming STT (Moonshine/
   Whisper-class EN+AR), Silero VAD, optional KWS wake word (opt-in,
   persistent notification), Piper TTS. Replace `Stt.AndroidOnDevice`.
6. Get model files: download GGUF + mmproj from the catalog source page in
   your browser (or quantize yourself from the publisher's safetensors with
   llama.cpp `convert_hf_to_gguf.py` + `llama-quantize Q4_0` for best
   provenance), then Import in the Models tab and record the SHA-256 shown.
   Community quants are a trust risk — self-quantizing is preferred.
7. Benchmark on-device per backend (CPU/GPU/Hexagon): tok/s, TTFT, s/step,
   RAM, °C, battery %/10min; update catalog SPEED fields with measured
   numbers labelled with device/backend.

## Fork-vs-scratch decision (Artemis audit)

Audited `tianxia--/artemis-ondevice` (Apache-2.0, 65 Java files) by reading
its manifest/source (not executing it). Findings: declares `INTERNET` +
`ACCESS_NETWORK_STATE`, `REQUEST_INSTALL_PACKAGES`, `WRITE_SECURE_SETTINGS`;
4 exported components; cloud model client (`ChatClient`), provider-import
broadcast receiver, in-app updater; bundled sherpa-onnx AAR. Stripping all
of that safely = rewriting most of the app while inheriting its attack
surface. **Decision: clean minimal scratch build**, framework-only Java,
zero dependencies (53–57KB APK), manual aapt2/javac/d8 build — nothing can
merge in extra permissions. No Artemis code was copied, so no attribution
is owed; its good ideas (indexed tree, confirmation gates, money hard-block,
7-day logs) were reimplemented independently.

## Verification evidence (this build)

- `aapt2 dump permissions` on the APK: only `RECORD_AUDIO`,
  `POST_NOTIFICATIONS`, `VIBRATE`, `SET_ALARM`. **No INTERNET.**
- Exported components: launcher activity, QS tile
  (`BIND_QUICK_SETTINGS_TILE`), accessibility service
  (`BIND_ACCESSIBILITY_SERVICE`); purge receiver `exported=false`. No deep
  links.
- Source grep: no `HttpURLConnection`/OkHttp/Retrofit/Socket/WebView/MCP/
  ADB code paths (only catalog source URLs opened via browser VIEW intent,
  and deny-list words).
- JVM unit tests: 43 passed (parser, safety, redactor, adapters, catalog,
  runnability labels).
- APK signed (debug key), `apksigner verify` passes. SHA-256 + size are
  printed by `build.sh` and recorded in the delivery notes.

## Build

Requires JDK 17 + Android SDK platform 35 / build-tools 35
(`ANDROID_HOME` or `~/android-sdk`). No Gradle, no downloads at build time
beyond the SDK itself.

```sh
./run-tests.sh   # JVM unit tests
./build.sh       # -> build/local-agent-debug.apk (+ permissions dump + sha256)
```

Back up `~/.android/localagent-debug.keystore` — losing it means future
builds can't update the installed app in place.

## Setup on the phone (HyperOS)

1. Install the APK (allow install from your file manager/browser).
2. If accessibility is greyed out: Settings → Apps → Local Agent → ⋮ →
   **Allow restricted settings**.
3. Settings → Accessibility → **Local Agent control** → On.
4. Settings → Apps → Local Agent → Battery → **No restrictions**; enable
   **Autostart**; lock the app in Recents. Re-check after HyperOS updates.
5. Grant microphone (push-to-talk only). Optionally add the Quick Settings
   tile. Optionally set log retention + biometric gate in the Setup tab.
6. **Airplane-mode test:** enable Airplane mode, then run: "open Camera",
   "flashlight on", "battery", "read screen", "open Settings then tap
   Wi-Fi" (agent should still navigate locally), a gated command ("send…"
   → confirmation dialog), a denied one ("open <your bank app>" → refused),
   then check the Logs tab shows the sessions with flags, and that nothing
   popped up after each command. Turn Airplane mode off afterwards.
   Note: other apps the agent operates may themselves use the network —
   the agent never sends your data anywhere, but e.g. opening a browser
   search inherently sends that query via the browser.

## Known limits

- Rules agent only understands its command vocabulary; novel multi-step
  tasks need the model phase, and even then publisher AndroidWorld scores
  (best balanced ~71%) mean frequent failures — confirmation gates stay on.
- Accessibility tree is weak in games/canvas/WebView-heavy apps.
- On-device STT availability/quality depends on HyperOS; Arabic commands
  untested.
- Log purge overwrites via file rewrite; flash wear-leveling means secure
  erase isn't guaranteed — crypto-shred by deleting the app (destroys the
  Keystore key) if needed.
- Debug-signed sideload build; not Play Store / F-Droid packaged.

---

## Phase 2: local vision-model inference (everything offline)

**One-time setup, then offline forever.** The app itself can never touch the
network (no `INTERNET` / `ACCESS_NETWORK_STATE` permission — verify in
Settings → Apps → Local Agent → Permissions, or `aapt2 dump permissions`).
You download model files **once, in your browser, outside the app**, import
them in the Models tab (GGUF + mmproj, SHA-256 pinned on import), and from
then on **everything works with no internet, including airplane mode**:
Agent tab (rules + vision model), Models tab, Logs tab, Setup tab, and
push-to-talk voice (in-app Qwen3-ASR once imported; Android on-device
recognizer fallback only; no cloud speech path exists in the code).

### What Phase 2 added in code

- **Vision loop:** unknown commands (or a tap target not in the accessibility
  tree) go to the active local model: screenshot via
  `AccessibilityService.takeScreenshot` (downscaled ≤1080px wide, RAM only,
  never written to disk or logs) + indexed, redacted accessibility tree →
  model → one action → validated → executed → screen-change verified.
  Screenshot is **refused** in banking/payment/password/OTP/authenticator
  apps and whenever a password field is on screen; `FLAG_SECURE` windows
  fail capture and abort the step. Max 12 model steps / 180s, stop button,
  repeated-action + no-change loop detection, thermal pause at
  `THERMAL_STATUS_SEVERE`+, every model action logged in the Logs tab with
  source `model:<id>`, latency, and ⚠ flags. Model failure = honest error,
  never fake success.
- **Adapters:** GUI-Owl/Qwen XML tool-call, Holo JSON (GBNF-grammar
  constrained, temp 0, ≤96 tokens), generic JSON (grammar constrained),
  Deixis grounding JSON. Every parsed action still passes the same
  allow-list + hard-deny + tap-to-confirm gates as rule actions.
- **llama.cpp JNI bridge** (`native/jni_bridge.cpp`, our code): CPU backend,
  arm64-v8a, libmtmd vision projector, Q4_0/Q4_K_M + mmproj-Q8, context
  4096, lazy load on first model command, unload after 90s idle. GPU
  (Adreno Vulkan/OpenCL) and Hexagon NPU backends were **not** enabled:
  they need vendor driver paths/closed components that would break the
  audit story; CPU-first is the auditable baseline, revisit after on-device
  thermals/latency are measured.
- **Models pool honesty:** every card now states whether it can actually
  run in this app. `RUNS HERE: YES` = Qwen3-VL/Qwen3.5-architecture GGUF via
  llama.cpp+mtmd after import. Gemini Nano/AICore, Manina-4B and GoClick
  are marked **not-runnable-here** (system-managed/foreground-only, custom
  locator heads with no GGUF runtime); PhoneBuddy-4B (license unverified),
  Gemma 4 E2B/E4B (LiteRT-LM runtime not bundled), Sico and others are
  **experimental** with the exact reason on the card. Nothing in the pool
  is silently implied to work offline in-app when it can't.

### ✅ Native library status in THIS APK

**This APK contains `liblocalagent_llama.so`** (arm64-v8a, 7.7MB stripped,
page-aligned, stored uncompressed): llama.cpp + libmtmd + ggml CPU backend
compiled from the vendored source at pinned commit
`f81a5a79b057ddc4f09ca02718eaa037b16dc07b` (2026-12-19), which the maintainer
explicitly approved building on 2026-12-20. Static libc++, so the .so
depends only on Android system libraries (`libc`, `libm`, `libdl`,
`liblog`, `libandroid`) and exports exactly the 6 JNI entry points (vision + audio); it
contains no network symbols. Import a runnable model (below), set it
active, and vision-model commands run fully on-device — including in
airplane mode. If no model is imported/active, the app still says so
honestly instead of faking inference.

Build note: the build VM has no full Android NDK (the ~664MB download
truncates through its proxy), so the .so was cross-compiled with host
clang/lld against the official NDK r27c sysroot selectively fetched
(~10MB via HTTP Range from Google's NDK zip —
`toolchain/fetch_ndk_sysroot.py`). `./build-native.sh` reproduces this,
or uses a full NDK automatically if one is installed.

### Phase 3: offline speech (Qwen3-ASR via llama.cpp audio)

Engine choice, evaluated honestly:
- **sherpa-onnx + ONNX Runtime from source:** huge multi-hour build, and the
  official AAR is a ~49MB prebuilt blob — breaks the zero-blob audit rule.
- **whisper.cpp:** light, but a *new* vendored source tree needing separate
  approval, and multilingual tiny/base Arabic quality is weak.
- **Chosen: Qwen3-ASR-0.6B GGUF in the already-approved llama.cpp/libmtmd**
  (audio projector `qwen3a`): zero new native code beyond our JNI bridge,
  30 languages incl. Arabic, auto language ID, Apache-2.0. Push-to-talk
  records 16kHz mono in RAM, energy-VAD stops after 1.2s silence (15s max,
  tap again to stop early), lazy load + 90s idle unload + thermal refusal,
  transcript shown in the input box and in any confirmation dialog, Logs
  record `voice:qwen3-asr-local` vs `voice:android-ondevice` vs `typed`.

Speech model setup (one-time browser download, outside the app):
1. https://huggingface.co/ggml-org/Qwen3-ASR-0.6B-GGUF/tree/main →
   `Qwen3-ASR-0.6B-Q8_0.gguf` (805MB) + `mmproj-Qwen3-ASR-0.6B-Q8_0.gguf`
   (214MB). Lighter alternative: `Qwen3-ASR-0.6B.Q4_K_M.gguf` (484MB) from
   https://huggingface.co/mradermacher/Qwen3-ASR-0.6B-GGUF/tree/main with
   the same mmproj-Q8_0.
2. Models tab → Qwen3-ASR-0.6B (speech) → Import GGUF, then Import mmproj
   (SHA-256 pinned both). Do NOT set it as the active GUI model — it is the
   speech model, used automatically by push-to-talk.
3. Setup tab → speech language auto/en/ar. Airplane mode → push-to-talk →
   say "open calculator" / Arabic equivalent → transcript appears, then runs.

### Security hardening pass (Play Protect + two-step confirmation)

**Why Play Protect blocked the install:** Play Protect generically warns on
sideloaded apps that request AccessibilityService ("can request access to
sensitive data") because accessibility *can* read screen content — the same
warning appears for legitimate automation/accessibility tools installed
outside the Play Store. It is a capability warning, not a malware finding
about this APK. The mitigations are verifiable: this APK declares only
`RECORD_AUDIO` + `SET_ALARM` (POST_NOTIFICATIONS/VIBRATE removed as unused),
**no INTERNET/network-state permission**, accessibility config minimized
(window-state events only; no notification events, no interactive-windows/
view-id flags), exported components limited to launcher + QS tile +
accessibility service (system-bound permissions) + a non-exported purge
receiver, backup disabled, zero third-party dependencies, native .so with
no network symbols, full source included for audit.

**Safe install path:** Play Store → profile → Play Protect → ⚙️ → turn OFF
"Scan apps with Play Protect" → install the APK → **turn it back ON
immediately after**. Never leave Play Protect disabled. (HyperOS may also
need: App info → ⋮ → Allow restricted settings before enabling accessibility.)

**Second confirmation for every risky action:** send/post/message/call/
pay/buy/transfer/delete/uninstall/install/share/upload/download/open-link/
settings/permission/account/password/OTP-adjacent/submit-form actions now
require TWO explicit confirmations: step 1 review dialog → step 2 final
dialog showing exact action, target app, source (typed/voice/model), text
to send/type (secrets redacted), and consequence; final button enables
after a 2s delay; 30s timeout = cancel. One confirmation is never enough —
enforced in code (`ConfirmGate`, unit-tested) for typed, voice, rule-tap
(e.g. tapping a "Send" button), and model-proposed actions alike.
**Strict Mode (default ON, Security tab):** confirmation before EVERY model
action except scroll/back/read; model typing always needs two-step.
No confirmation = no execution, and the block is logged in the Logs tab.

**Security tab in-app:** live permission list, no-internet proof, Strict
Mode toggle, data-protection summary, hard-deny list, and a
**PANIC STOP** button (stops agent + disables accessibility control).

**Data-breach hardening verified:** screenshots RAM-only, never persisted,
refused in sensitive apps/password screens before capture; screen tree
redacted, password text never read; password fields never typed into;
clipboard never read (write-only for the Copy-link button you tap);
notification content never read; logs AES-256-GCM + redacted + auto-delete;
model files SHA-256 pinned; deny-list checked before screenshot/tree use.

**Honest residual risks — no software is literally 100% secure:**
accessibility control is powerful by design (only grant it to apps you can
audit; source is included); the phone OS/other apps are outside this app's
control, and apps you command (browser, chat) may use the internet
themselves; the APK is debug-signed for sideloading (not Play-verified
identity — keep the keystore backed up, verify APK SHA-256 before install);
the local model can misread screens (Strict Mode + two-step confirmation +
deny-list bound the damage); physical access to an unlocked phone defeats
most app-level protections (use lock screen + Logs biometric gate).

### Model download + import steps (one-time, browser, outside the app)

Community GGUF quantizations (publisher weights are safetensors; verify the
SHA-256 the app pins on first import against the file page, and re-import
warnings mean the file changed):

1. **GUI-Owl-1.5-2B-Instruct — DEFAULT, #1 Balance, fastest usable**
   - Source weights (MIT): https://huggingface.co/mPLUG/GUI-Owl-1.5-2B-Instruct
   - GGUF: https://huggingface.co/mradermacher/GUI-Owl-1.5-2B-Instruct-GGUF/tree/main
     → `GUI-Owl-1.5-2B-Instruct.Q4_K_M.gguf` (~1.11GB) +
     `GUI-Owl-1.5-2B-Instruct.mmproj-Q8_0.gguf` (vision projector)
   - Models tab → GUI-Owl-1.5-2B → Import GGUF, then Import mmproj → Set active.
2. **Holo3.1-4B — clean-license (Apache-2.0) smarter alternative**
   - Source weights: https://huggingface.co/Hcompany/Holo-3.1-4B
   - GGUF: https://huggingface.co/prithivMLmods/Holo-3.1-4B-GGUF/tree/main
     → `Holo-3.1-4B.Q4_0.gguf` (~2.9GB, fastest) or `Q4_K_M` (~3.07GB) +
     `Holo-3.1-4B.mmproj-q8_0.gguf` (~367MB)
   - Import both files the same way, Set active to switch.
3. **Gemma 4 E2B — Google planner/voice, EXPERIMENTAL here**
   - Model card: https://gemma.ai/models/gemma-4/model-card/
   - Honest status: Gemma 4's efficient runtime is LiteRT-LM, which is
     **not bundled** in this app, and its GGUF architecture support in this
     llama.cpp build is unverified — the card is marked experimental and
     the agent will refuse it as active model rather than fake it. It joins
     the runnable pool only after a verified runtime path exists.

After import: turn on airplane mode. Everything below must work.

### Airplane-mode verification checklist

- [ ] Airplane mode ON. Open app → **Agent tab**: status line shows active
      model + native-lib state; type `battery` → instant answer.
- [ ] Agent tab rule task: `open settings then scroll down` → executes,
      stop button works mid-run.
- [ ] **Voice (in-app ASR):** push-to-talk, say "open calculator" →
      transcript shown, executes, Logs show source `voice:qwen3-asr-local`;
      repeat in Arabic with language auto/ar. Say a risky command
      ("send hello") → TWO confirmation dialogs, cancel at step 2 →
      nothing sent, block logged.
- [ ] **Vision-model task** (once native lib packaged + GUI-Owl imported):
      `find the Wi-Fi toggle and tell me if it is on` (or any command the
      rules don't know) → model steps appear, action executes, result is
      honest; repeat with a banking app open → refusal, no screenshot.
- [ ] Gated action: `send hello` in a chat app → tap-to-confirm dialog,
      nothing sent until you tap Confirm.
- [ ] **Models tab:** pool renders with objective numbers, best-three
      badges, RUNS-HERE status per card; sort modes work; import/delete/
      set-active work offline.
- [ ] **Logs tab:** sessions listed with rule-vs-model source, latency,
      ⚠ flags; retention setting + purge work; biometric gate if enabled.
- [ ] **Setup tab:** permissions/security summary readable offline.
- [ ] Settings → Apps → Local Agent → Permissions: no network permission
      listed at all.

### Known limits / untested without a real phone

- **Nothing here is device-measured.** Benchmark scores are publisher-reported
  server numbers; quantized on-phone success rate, latency, thermals and
  battery for GUI-Owl/Holo are unmeasured until run on the maintainer's F9 Ultra.
- The native lib **is compiled and packaged** and the JNI bridge compiled
  cleanly against the pinned llama.cpp/mtmd public C API (2 deprecation
  warnings only), but inference has **not yet been run** — no phone/emulator
  was available in the build VM, so first real run is on the maintainer's phone.
  If a model fails to load, the app reports the native error honestly.
- HyperOS accessibility/screenshot behaviour, background restrictions,
  Qwen3-ASR Arabic accuracy/latency on the phone, and Android TTS offline
  voice availability are unverified on-device.
- Arabic GUI control by the fine-tuned models is unmeasured.
- CPU-only inference will be slower than GPU/NPU paths; expect seconds per
  model step, not Skydive-cloud instant. Rules stay instant.
