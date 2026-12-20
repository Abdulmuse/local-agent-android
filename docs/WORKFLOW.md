# Autonomous development workflow

Goal: a local, offline Skydive-like Android agent. Core first — no feature
cycles until the core acceptance checklist passes on a real device.

## Loop (gated by evidence)

1. Pick ONE core item (voice transcription, command execution, stop/cancel,
   simple UI). Nothing else.
2. Implement + unit tests.
3. Push. CI must go green: JVM tests, APK build, exact permission set,
   network-code confinement, Android emulator smoke (install, launch,
   accessibility enable, typed core commands, Stop lifecycle, honest
   model state) with screenshot artifacts.
4. Fix CI failures iteratively; never report "done" on a red run.
5. Only a CI-green build goes to the device tester with the numbered
   acceptance checklist. Screenshot of a failure = spec for the next fix.
6. Separate proven from unproven in every report. CI green proves the
   shell/accessibility/deterministic paths on x86_64 emulator only — not
   native inference, speech quality, HyperOS behaviour, or latency.
   Those are proven only on the target phone.

## Rules

- Stop feature work when the core fails; resume only after acceptance passes.
- Same core step failing twice for the same reason: say plainly what cannot
  work and why instead of shipping another guess.
- Bundle everything except large models; one-tap hash-verified model
  downloads; internet only for user-tapped downloads.
- Two-step confirmation for risky actions; hard-deny banking/password/OTP.
- No scheduled improvement cron until CI core + device acceptance pass.

Abdul standing instruction 2026-12-20: all permissions allowed for this project workflow; do not wait for his acceptance again. Proceed autonomously develop/test/push/CI iterate. (System approval cards may still appear; that is runtime, not Muse asking.)
