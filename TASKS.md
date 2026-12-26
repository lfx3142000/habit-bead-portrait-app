# Habit Beads TASKS

## Current status
The portrait app builds on `main` through GitHub Actions. Debug builds run unit tests and lint before APK upload.

## Options handoff check

- [ ] Compare the displayed version and Android version code with the installed APK. CI uses 1000 plus the run number for the version code.
- [ ] On a disposable emulator only, give a test habit two beads today and a three-day goal. Open **Erase all habits and restore defaults…** and check that the warning names habits, history and weekly goals. Choose **Cancel**. Repeat using Back. After restarting, verify both beads and the goal remain. Do not confirm erasure.

## Palette readability check

Build 43 showed a narrow outline instead of the Dusk label in Options. Palette buttons now wrap to fit the dialog. [Verified on API 33 at 360 dp with 100% and 130% font scales](docs/PORTRAIT_SMOKE.md).

- [x] On a narrow portrait screen, open Options at default and enlarged font sizes. Verify Linen, Mist, Sage and Dusk each have a readable label and independent tap area.
- [x] Select Dusk, reopen Options and check the selection. Expand Show last 7 days and scroll to confirm all palette choices and Done remain accessible. Restore the original palette.

## Rolling seven-day progress

Open Options and tap **Show last 7 days** to see each habit’s active days. Each local date from six days ago through today counts once if it has any beads. The grid refreshes its date range within a minute of midnight. Closing Options collapses the summary. Tap **Set goal** beside a habit to choose 1–7 active days. Goals start unset. Tap the goal and choose **No goal** to clear it. Meeting a goal adds a quiet label without limiting further progress.

Local preferences store goals by Room habit ID. Deleting a habit removes its goal. Restoring defaults erases all habits, bead history and weekly goals. No Room migration is required.

Phone check with a test habit
1. Tap today three times and yesterday once. Open the summary and expect 2 days.
2. Close Options and hold today twice. Expect 2 days with one bead remaining today.
3. Remove today's last bead. Expect 1 day. A bead seven days ago should leave that unchanged.

4. Set a 2-day goal and add another bead yesterday. Expect 1 day. Add a bead today and expect “2 days · Goal met”.
5. Rename and reorder the habit, restart the app and verify its goal. Clear it with **No goal** and verify both active days remain.

## Completed
* [x] Basic Android project structure
* [x] Kotlin/Compose setup
* [x] Landscape-only MainActivity
* [x] GitHub Actions debug APK workflow
* [x] Confirm GitHub Actions build passes
* [x] 14-day bead tracker grid
* [x] Square bead cells
* [x] Tap bead cell to increment count, up to 9
* [x] Long-press bead cell to decrement count
* [x] Local persistence prototype using SharedPreferences
* [x] Add habit flow
* [x] Edit habit by tapping habit title row
* [x] Add optional subtitle field for habits
* [x] Add longer default sample habit title/subtitle for layout testing
* [x] Delete habit from the edit dialog with confirmation
* [x] Reorder habits with long-press drag on grip handle
* [x] Remove visible daily counts/targets from main grid
* [x] Reset test data action
* [x] Move tracker UI out of MainActivity.kt into HabitBeadsApp.kt
* [x] Reduce MainActivity.kt to app entry point only
* [x] Split models/constants into Models.kt
* [x] Split date helper into DateHelpers.kt
* [x] Add basic accessibility descriptions for habit rows, drag grips, day headers, bead cells, and color choices
* [x] Add empty state when all habits are deleted
* [x] Move reset action into Options dialog to reduce main tracker clutter
* [x] Improve top bar balance by keeping primary action focused on Add habit
* [x] Add simple Habit Beads launcher icon resources
* [x] Add branded Compose color scheme
* [x] Compact grid layout based on phone screenshot feedback
* [x] Add status bar safe top padding so the title is not cut off
* [x] Add selectable color themes in Options: Warm, Ocean, Forest, and Grape
* [x] Add Room dependencies and KSP
* [x] Add Room entities, DAOs, database, provider, and repository
* [x] Wire tracker UI to Room-backed repository for habits and bead counts
* [x] Remove legacy SharedPreferences habit/count storage helper after Room wiring
* [x] Persist selected theme choice through AppPreferences
* [x] Add explicit loading state while Room initializes
* [x] Split app theme into AppTheme.kt
* [x] Split tracker screen and major Compose components into separate files
* [x] Clean up Room count persistence so decrementing to zero removes the entry instead of storing a zero row
* [x] Add build/test information to Options for manual APK testing
* [x] Tune smooth two-axis table scrolling after phone testing
* [x] Verify Room persistence after close/reopen
* [x] Verify selected theme and bead-number preference persist after close/reopen
* [x] Verify decrement-to-zero persists as empty after close/reopen
* [x] Consider migration from old SharedPreferences test builds into Room
* Historical widget configuration notes predate the portrait manifest. See milestone 9 for current acceptance work.
* [x] Decide monetization scope: free-only, one-time Pro, or optional supporter tier
* [x] Confirm AndroidManifest.xml has no unnecessary exported components
* [x] Confirm android:allowBackup="false" is set
* [x] Confirm android:usesCleartextTraffic="false" is set
* [x] Confirm no runtime permissions added without documented reason
* [x] Confirm ProGuard/R8 release build configured with minification and resource shrinking
* [x] Confirm no habit data logged to logcat (zero Log.d calls in Kotlin source)
* [x] Cap stress test scope at 20 habits maximum (users will not exceed this)

## Current implementation notes
* Room now owns habit and bead count persistence through HabitRepository.
* Existing installs from pre-Room builds may start fresh because SharedPreferences data is not migrated into Room yet.
* Theme choice persists through AppPreferences.
* The app shell/theme, tracker screen, state cards, habit rows, bead cells, and editor dialog are split into smaller Compose files.
* Zero-count entries are now removed from Room through HabitEntryDao.clearEntry().
* Options now displays the debug build label, local storage note, and restart/persistence test reminder.
* Security validation completed: manifest flags confirmed, ProGuard confirmed, no data logging confirmed.
* Performance stress test scope set to a maximum of 20 habits by design.

## Local backup and restore

* [x] [Design v1 and synthetic acceptance matrix](docs/LOCAL_BACKUP_RESTORE.md). Planning only.
* [ ] Agree on portability rules and limits. Prove v1 migration, single-store settings, crash recovery and deliberate empty-state preservation.
* [ ] Verify bounded export, strict parser, normalized round trips and read-only preview with malformed-file and cancellation tests.
* [ ] Require verified safety copy, explicit confirmation, revision check and atomic replacement. Pass interruption, collision, repeated import and entitlement tests.
* [ ] Complete separate disposable physical-device picker and recovery checks before rollout.

## Next tasks
* [ ] Choose next roadmap direction from `docs/PORTRAIT_ROADMAP_OPTIONS.md`
* [ ] Design and update app icon (replace placeholder launcher icon with final branded artwork)
* [ ] Create release keystore and configure GitHub secrets for signed AAB builds
* [ ] Wire Google Play Billing for the `premium_unlock` one-time product
* [x] API 33 emulator rotation and persistence checkpoint with 5 and 20 synthetic habits. [Run 51804631728](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51804631728) and [filtered log](docs/portrait-rotation.log). Each fixture passed 20 alternating configuration changes and a separate cold launch. The log lists ID, name, today's count and weekly goal in display order. Only Top, Middle and Last were tapped. All rows were reached in portrait. Landscape coverage was limited to orientation and app visibility.
* Emulator gfxinfo flagged 49/59 and 149/193 frames respectively during logging and grid traversal. Five rows fit without scrolling. The 20-row sample includes swipes. Software rendering and mixed interactions limit interpretation. Physical phone smoothness remains unverified.
* [ ] Complete Manual QA checklist from `docs/GOOGLE_PLAY_RELEASE_PREP.md`
* [ ] Set up Google Play Console app listing, store screenshots, and Data Safety form

## Milestone 9 · Home-screen widgets and phone QA

Owner-requested scope after reversible recovery and before release. Keep the ten-milestone roadmap. See [widget scope and acceptance checks](docs/PORTRAIT_ROADMAP_OPTIONS.md#milestone-9--android-home-screen-widgets).

- [ ] Add configurable compact single-habit and larger multi-habit widgets with one-tap local bead logging, daily counts and optional rolling weekly progress.
- [ ] Use responsive themed layouts, clear accessible labels and explicit privacy controls for selected habits.
- [ ] Verify generation, activation epoch, habit identity and entitlement through the exclusive owner before every action. Reject stale, locked, restored or recovery-in-progress actions safely.
- [ ] Refresh from committed state after app or widget changes and local date transitions. Test rapid taps, process restart, reboot, widget restore and remapping, recovery and undo, privacy and physical phone accessibility.

## Roadmap options to choose from
See `docs/PORTRAIT_ROADMAP_OPTIONS.md` for candidate plans covering:
* Tracker/table polish, including scrolling for many habits
* Milestone 9 home-screen widget acceptance checks
* Monetization options
* Free vs Pro feature split
* Product principles for keeping the app calm and local-first

## Do not add yet
* Login
* Backend
* Cloud sync
* Analytics
* Billing, unless a Pro/supporter plan is chosen first
