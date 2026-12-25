# Portrait palette test

[Run 51766269188](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51766269188) passed on API 33 at commit `f98b28cfb7440ce00f7ef4cca5cb14e0023322ea`. The workflow built the current app source as version code 1001 on a clean emulator. It did not install the expired build 48 artifact.

Android reported `w360dp-h752dp` in portrait at both font scales. The 1080 × 2400 display used 480 dpi (1080 × 160 / 480 = 360 dp). Each palette had a separate tap point. The test sampled button fill colors after selecting Mist, Sage and Dusk, verified Dusk after Done and reopening Options, expanded the weekly summary, swiped to the Build section, used Done and restored Linen.

Reopened Options at 100% and 130% font scale, respectively. These resized previews come from the emulator log.

![Default scale, three controls above Dusk](palette-1.0.png)
![130 percent scale, two rows of two controls](palette-1.3.png)

Run **Portrait palette** manually to repeat. Review previews for text clipping alongside the automated color checks. The evidence artifact includes full screenshots and logs for seven days.

## Archived upgrade check

# Portrait upgrade smoke test

The pinned APKs have expired. Use the opt-in Portrait upgrade smoke workflow on a clean disposable API 33 portraitSmoke emulator only. It verifies pinned ZIPs for builds 43 and 48. After expiration, use retained 43.apk and 48.apk with the workflow emulator settings and run `python3 scripts/portrait_smoke.py`.

1. Add SmokeHabit, two beads today and a three-day goal on 43.
2. Update in place to 48. Verify both beads, one active day, goal and installed version.
3. Open the erase warning and choose Cancel only. Force-stop and recheck the records.
4. Check palette accessibility labels at 576dp (1080 px at 300 dpi) and 130% font scale. Inspect 48-palette.png separately for clipping. The first PASS line covers data checks only.
