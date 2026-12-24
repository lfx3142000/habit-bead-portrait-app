# Portrait upgrade smoke test

Use the opt-in Portrait upgrade smoke workflow on a clean disposable API 33 portraitSmoke emulator only. It verifies pinned ZIPs for builds 43 and 48. After expiration, use retained 43.apk and 48.apk with the workflow emulator settings and run `python3 scripts/portrait_smoke.py`.

1. Add SmokeHabit, two beads today and a three-day goal on 43.
2. Update in place to 48. Verify both beads, one active day, goal and installed version.
3. Open the erase warning and choose Cancel only. Force-stop and recheck the records.
4. Check palette accessibility labels at 360dp and 130% font scale. Inspect 48-palette.png separately for clipping. The first PASS line covers data checks only.
