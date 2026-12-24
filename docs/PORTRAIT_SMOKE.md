# Portrait upgrade smoke test

Run **Portrait upgrade smoke** manually while the pinned APK artifacts are available. An explicit `[portrait-smoke]` marker on a main push changing the workflow or script also opts in. The standard Linux runner requires KVM. Only use the fresh disposable portraitSmoke emulator. The test uses Android UI Automator dumps and ADB against the archived APKs, without an instrumentation build.

After artifact expiry, reproduce with retained copies of the same APKs as 42.apk and 43.apk. Follow the emulator setup in the workflow and run `python3 scripts/portrait_smoke.py` on a clean English API 33 AVD at 1080 × 2400, density 360, port 5554. Avoid crossing local midnight.

1. Launch build 42 and add SmokeHabit. Tap today's cell twice. Confirm its accessibility count is 2.
2. Force-stop and install build 43 with adb install -r, without clearing data. Confirm 2 beads and Options → Show last 7 days → 1 day.
3. Set a 3-day goal for SmokeHabit. Close Options, force-stop and relaunch.
4. Confirm 2 beads, 1 day and Goal 3 days on that habit. Check the evidence screenshots and log. An upload alone does not establish success. Require the final PASS line and successful job.

## First attempt

[Run 51475686604](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51475686604) verified both ZIP hashes and usable KVM. Setup exited before boot because the assumed default AVD directory lacked config.ini. The workflow now sets ANDROID_AVD_HOME and passes the AVD path directly. This adjustment and all runtime checks remain unverified.
