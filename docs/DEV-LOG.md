# Local Agent — secure offline Skydive alternative for a flagship Android phone

## Simple UI by default (20 Dec 2026, improvement loop)

- **Interface: Simple (default) / Detailed** — new toggle at the top of
  Setup, saved on-device. Simple = clean home screen (command + voice +
  status), 6 example chips, one-line install cards, presets without
  essays, model cards with stats + Install/Set active only (Source /
  Copy / Import / Delete behind **Details**), collapsible Tips and
  Data-protections, short Setup/Security text.
- **Safety is never hidden by Simple:** warning badges
  (license-gated/contamination), install consent dialog (size, host,
  hash), confirmations, and voice diagnostics when mic/ASR is broken
  always show. Detailed restores every explanation, rank badges,
  category best-three and the excluded-models list.
- Fixed a stale Setup security line that still claimed "No INTERNET
  permission" — now states the real downloads-only policy.
- Permissions identical to previous APK; network code still only
  ModelDownloader. 223 JVM tests pass. Rollback:
  `local-agent-before-simple-ui.apk`. APK SHA-256: `9107c066e89f0fea6f2405a477c349eae10b423ef430140a200e1b8707041042`.

## Local tools + wake-word settings + model presets + Strict OFF (20 Dec 2026, improvement loop)

- **Built-in offline tools (tool pack v1, no download, no internet):**
  `calculate 2+3*4`, `15% of 200`, `20 percent off 50`,
  `convert 5 km to miles`, `100 fahrenheit to celsius`, kg/lb, L/gal,
  km/h/mph, GB/MB, hours/minutes, `tip 15% on 80 split 4`,
  `split 120 between 4`, `percent change from 80 to 100`,
  `average of 2, 4, 9`, `word count …`, `days between 2026-12-20 and
  2027-01-01`, `bmi 70 kg 175 cm`, `255 in hex`, `2026 in roman`,
  `flip a coin`, `roll a die`, `random number between 1 and 10`.
  Safe expression parser (no scripting/eval), Arabic-Indic digits,
  hard caps (length/depth/exponent/factorial) — hostile input gets an
  error, not a hang. Computed by audited code, logged in Logs with the
  tool name, works with accessibility off / in any app. Currency
  conversion is refused honestly (no bundled/live rates, no made-up
  numbers). Downloadable hash-verified tool packs are a later step;
  nothing loads external code.
- **Wake word “Agent” — all three modes in Setup** (Off / Screen-on
  only [default] / Always listening) + customizable phrase (validated;
  common words like “ok” refused). **Honest status: the acoustic
  detector model is not bundled yet, so this build does NOT listen in
  the background** — settings are saved for when the small on-device
  keyword model lands, and Setup says so. What works now:
  “Agent, open Camera” via push-to-talk / bubble / typing strips the
  phrase and runs through the same safety gates; a bare “Agent” is
  answered locally. QS tile subtitle now shows the wake mode.
- **Model presets (Models tab, one tap):** Best success rate
  (Holo3.1-4B + Best outcome), Best value (GUI-Owl-1.5-4B + Best
  outcome), Best efficiency (GUI-Owl-1.5-2B + Fast), Best speed with
  high success (GUI-Owl-1.5-4B + Fast). Applying a preset downloads
  nothing (Install stays a separate tap); manual model choice =
  Custom. Transcriber (Qwen3-ASR) is a separate role, untouched.
- **Strict Mode now OFF by default** (the maintainer's correction): only risky
  actions ask — always with two confirmations; model typing also
  stays two-step. Toggle remains in Security. Existing explicit
  Strict-ON choice is preserved.
- Permissions unchanged (RECORD_AUDIO, INTERNET + ACCESS_NETWORK_STATE
  for user-tapped allow-listed downloads only, SET_ALARM). 208 JVM
  tests pass (incl. 2000-case tool fuzz). Previous build kept as
  `local-agent-before-tools-wake-presets.apk`.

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

A fully local, offline Android phone-control agent. **The app has no
`INTERNET` permission** (verified in the built APK, see below), no analytics,
no crash SDKs, no MCP server, no ADB bridge, no WebView, no cloud endpoints,
and zero third-party dependencies. Nobody can access your device data through
it, because there is physically no network path in the app.


## Access from anywhere + voice diagnostics + parser fix (20 Dec 2026)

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

## UI redesign (20 Dec 2026)

Modern redesign after on-device feedback: gradient header with OFFLINE
badge, bottom navigation (Agent · Models · Logs · Security · Setup) with
icons, rounded cards, status chips, tappable example commands, searchable
model pool with stat blocks (intelligence / speed / hardware) and
best-three category cards, session log cards with expandable actions and
highlighted sketchy flags, a Security tab with permission checklist,
Strict Mode switch and Panic Stop, and a numbered Setup checklist.
Follows system light/dark theme; content respects status/navigation bar
insets (no overlap). All functionality and security properties are
unchanged: still no INTERNET permission (only RECORD_AUDIO + SET_ALARM),
two-step confirmation, Strict Mode on by default, deny-list, encrypted
auto-deleting Logs, model import with SHA-256 pinning. Previous build is
kept as `local-agent-before-ui-redesign.apk` for rollback.

## What works now (v1, this APK)

- **Instant deterministic agent** (rules + accessibility tree + intents, no
  model needed, sub-second): `open <app>`, `tap <text>`, `scroll/swipe`,
  `type <text>` into the focused field, `back/home/recents`, `flashlight
  on/off`, `volume up/down/mute`, `battery`, `time`, `read screen`,
  `set timer/alarm`, `call <number>` (opens dialer — you press call).
  Chain steps with "then". Max 20 steps / 60s, stop button, loop/no-change
  detection.
- **Push-to-talk** using Android's *on-device* speech recognizer only
  (the cloud-capable path is never used). Honest caveat: that recognizer is
  a system service we can't audit; sherpa-onnx in-app STT is the planned
  replacement. No always-listening/wake word (battery + privacy).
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
- JVM unit tests: 32 passed (parser, safety, redactor, adapters, catalog).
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
