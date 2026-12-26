# Milestone 6 — main debug build 57 verified

Supersedes the integration holds below. [Main be243a3](https://github.com/lfx3142000/habit-bead-portrait-app/commit/be243a3e6eb13f44745b3bcaf37f5b956eb22302) contains only the 12 app, schema and Android test file changes from candidate 44743c2. The parent is 57f7434. Candidate drivers, probe scripts and evidence stay on this branch. No release was built.

[Main CI 51867513072](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51867513072) passed assembly, debug JVM tests and lint. [Verification 51867896160](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51867896160) at 0d7770e downloaded artifact 17879518480 directly. It checked the main commit, run and archive digest and installed the extracted APK over original build 55 on four disposable API 33 emulators. [Selected job output](main-57.log). Evidence IDs in populated, archived-only, free and simulated order are 17881121127, 17880832203, 17881086413 and 17880678665.

- Archive SHA-256 13395941193b0837128af780895d758c89e5bb4900e8ad6b6ef4a125fe280b3c
- APK SHA-256 ae77b79bfd4ccf449bb518960b55083702b1a268ea2a4725022c95ad9a4bc121
- Matching signer SHA-256 f21d623809f14410a5df8b0a73b90771f060a385646d09bfcd055bc9f72496e5

All four passed through MainActivity with com.habitbeads.portrait and unchanged per-device UID, 1055 to 1057. Comparisons covered ordered rows including subtitles, duplicate names, archives, dated counts, goals, theme and numbers, cancellation, cold start and intentional absence of active habits. Free and simulated premium checked byte-identical preferences, custom color access, limits and disposable reset. Physical phone usability and Play purchases remain outside this check.

[Candidate 51865144078](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51865144078) reproduced e30ac2d5e9dabc5ec2d08f83413785bf623d2df622fda72390c0ab137d7e82e1. Three jobs passed. Simulated premium preserved the six original rows but an additional color assertion compared separate fractional slider taps across layouts. [Corrected run 51866284812](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51866284812) passed using each displayed red value (34 and 41) and checking original rows. Earlier process interruption run 51856176706 used the same database migration source. No injected process kills repeated on build 57. Do not downgrade a migrated database to v1.

# Milestone 6 — editor rotation and merge review

Candidate only. [Editor source 6330aab](https://github.com/lfx3142000/habit-bead-portrait-app/commit/6330aab1e4b9c2e18dc6509ecb811168c74b857d) and [final driver 51655a3](https://github.com/lfx3142000/habit-bead-portrait-app/commit/51655a3ba03bcf863998f1eff45d9c4f569c3391). [Run 51863696075](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51863696075) passed assembly, JVM tests, lint, Room schema comparison, 22 connected tests and the separate pending-tap test. [Selected log lines](draft-rotation.log) and [temporary emulator evidence](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51863696075/artifacts/17878019739). Debug APK SHA-256 e30ac2d5e9dabc5ec2d08f83413785bf623d2df622fda72390c0ab137d7e82e1 was checked before launch.

The activity ViewModel holds the draft only in memory. Each callback must consume the same draft once. The tracker drops an unavailable or changed target. Edit and archive also compare the original ID and habit fields within the transaction. Goal, history and order changes are independent. Connected tests rejected a second consumption, changed-row edits and deletes, and an archived target with no further revision.

On a new API 33 emulator the launcher went from 480 dp portrait through landscape and back for each dialog. Add retained the typed title and second swatch. Edit retained the target, title, changed subtitle and third swatch. Save changed only row 4 and advanced revision 3 to 4. Cancel, Android Back, rotation during Delete and Erase confirmations, and force-stop during an open draft together left the original SQLite snapshot and revision unchanged. Cold launch returned to the grid. No process-death draft restoration is intended. Custom RGB slider interaction and editing title text on an existing row were not independently exercised during rotation.

The 20,000-entry test passed through rapid taps, decrement, observed reorder and cold restart at 360 dp. [Initial pass](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51861601674). [Launcher lookup failure](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51861629079) had no confirmed cause. The driver now wakes the emulator and captures diagnostics. [Another run](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51862492585) passed drafts but the short drag left the original order at revision 20. The final driver slowed the gesture and required visible movement plus exact persisted order at revision 21. Software rendering showed 62 janky frames of 73. This does not establish phone performance.

## Merge assessment

No unresolved data-loss defect observed. Keep the branch isolated until the final binary is verified against signed build 55. Earlier signed populated and empty upgrades, interrupted migration recovery and synthetic local entitlement checks below cover the previous APK. Schema, import, signing and entitlement code are unchanged here. Before merge, update the old local-gates digest in signed-upgrade.yml to the independently checked candidate digest and verify signed in-place upgrade, cancellation, cold data and free/premium continuity on that exact build. No release or owner data involved. Physical responsiveness and usability belong to milestone 9. Real Play payment setup and purchase verification belong to milestone 10. Both remain unverified.

# Milestone 6 — local preference continuity

**Candidate only. No merge or distribution.** These tests establish behavior of a synthetic local flag only. They do not establish purchase ownership, license verification, store restoration or entitlement continuity through Play Billing.

[Run 51859831215](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51859831215) at [0d1341a](https://github.com/lfx3142000/habit-bead-portrait-app/commit/0d1341a6e31ce51baeea39b24a47cf25c0fbb6ab) passed both signed upgrade jobs, assembly, JVM tests, lint, schema comparison and the connected test task. The separate pending-tap fixture was not invoked. [Permanent log](local-gate-upgrade.log) and temporary [free](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51859831215/artifacts/17877501707) and [simulated premium](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51859831215/artifacts/17878027231) evidence.

## Method

The [workflow](../.github/workflows/signed-upgrade.yml) selects these two jobs with both [candidate-upgrade] and [local-gates] push markers. The [driver](../scripts/local_gate_upgrade.py) requires the disposable CI AVD, no installed package, original build 55 digest and a virgin preferences directory. It creates a synthetic Boolean and unrelated sentinel before first launch. After that it only reads the file. Both jobs exercised MAIN/LAUNCHER, verified matching signatures and unchanged package UIDs across install -r from version code 1055 to 1056, and verified the exact ordinary candidate APK digest. No APK was uploaded.

| Profile | Build 55 → candidate, Cancel and cold restart | After explicit disposable reset and relaunch |
|---|---|---|
| Free | Five habits retained. Sixth blocked. Custom color controls locked. | Three defaults, empty history, no goals. Two new rows allowed. Sixth still blocked. |
| Simulated premium | Six habits including a custom RGB sixth retained. Added a seventh with the same custom color. | Three defaults, empty history, no goals. Added three rows including a custom sixth. |

Before reset, each profile retained original ordered row fields and timestamps, one bead on Dec 24 and two on Dec 25, 2026 (emulator dates). Full preference bytes, including premium_unlocked, matched the initial fixture at every checkpoint through reset and subsequent additions. Per-profile hashes are in the log. Neither the settings schema nor the backup codec includes entitlement state. JVM codec checks cover omission and rejection of injected premium data. No live backup file was exported.

No purchase, account, credentials, billing connection or owner records were involved. Physical phone responsiveness and the policy for unsaved drafts during rotation remain separate open questions.

---

## Earlier checkpoint history

# Milestone 6 — pending writes and historical data

Candidate only. No merge or APK distribution. Physical Android unverified.

[Run 51858553923](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51858553923) on [26cc5ff](https://github.com/lfx3142000/habit-bead-portrait-app/commit/26cc5ff0501edc8635dc23e08976a8f5efebeb85) passed debug assembly, JVM tests, lint, schema comparison, 21 regular Android tests and one separate launcher instrumentation test. [Filtered output](pending-writes.log) and [temporary evidence](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51858553923/artifacts/17877222105). The application debug APK SHA-256 matched the previous ordinary candidate exactly (70e27bff4b5ef4986ce0ea2c9db9febfdcad9582de84f2d1b01bb9c0bd03fc53). Only the test APK and CI driver contain the new test logic.

## What the run proves

* [Disposable driver](../scripts/pending_writes.py) launched MAIN/LAUNCHER, edited the subtitle, and rotated landscape and back. The unsaved DiscardMe draft and dialog disappeared without committing. Reopening and saving KeepMe worked. Draft retention remains a UX decision. The driver selected Dusk, enabled numbers and set a three-day goal.
* After stopping the synthetic app the driver seeded four habits with 5,000 historical dates each, 8 through 5,007 days ago. It verified every original ID, local date, count and timestamp against the deterministic fixture, checked integrity and unique keys and compared snapshots. This tests reading existing history, not importing it.
* [PendingTapTest](../app/src/androidTest/java/com/habitbeads/app/PendingTapTest.kt) used cell centers verified by the launcher and held the existing owner queue with a test-only suspended command. Nine pointer taps across two habits queued before two activity recreations. Storage was unchanged while blocked. On release the same owner committed 6 and 3. Six more taps on the first cell took 6 to 9. Revision went from 7 to 19, exactly 12 changes. The cap prevents counting individual no-op deliveries from database state.
* Cold readback showed 20,002 rows. Long press reduced 9 to 8. Drag changed order from 1,2,3,4 to 1,2,4,3. Revision 21, both current counts, all prior history, saved subtitle, goal and display settings matched after another cold launch at 360 dp. No uncommitted process kill was simulated during this burst.

## One timing sample

API 33 GitHub-hosted emulator, SwiftShader software rendering, debug build, 480 dp burst. Instrumented activity start to first owner snapshot was 1,919 ms. Nine injected taps took 1,306 ms. Queue release to completion of a trailing snapshot command took 639 ms. Six cap-test taps including an idle wait and trailing command took 1,373 ms. These times include test overhead. Snapshot availability does not measure first visible frame. A separate post-relaunch sample including decrement and drag recorded 59 janky frames out of 72. It cannot isolate the burst or predict physical-device performance.

The first attempt stopped at an in-process accessibility lookup before injecting taps. The passing driver used externally observed target coordinates and independent Room and SQLite assertions. Repeat via the candidate pending-writes workflow on an isolated runner. Remaining gates include physical-device responsiveness, unsaved-draft policy, paid entitlement continuity, and any desired process-kill guarantees for queued but uncommitted edits.

---

## Earlier checkpoints

# Milestone 6 — interruption recovery

Candidate only. Do not merge or distribute. Physical Android remains unverified.

[Run 51856176706](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51856176706) at [b6ae0ce](https://github.com/lfx3142000/habit-bead-portrait-app/commit/b6ae0ce5ac7b333ce835df2336daca6b1bc25cdd) passed assembly, JVM tests, lint, schema comparison, 21 instrumentation tests and both API 33 launcher scenarios. [Permanent filtered logs](room-death.log) and temporary evidence for [populated](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51856176706/artifacts/17876176780) and [archived-only](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51856176706/artifacts/17876367110) profiles.

## Method

The [workflow](../.github/workflows/signed-upgrade.yml) requires both `[candidate-upgrade]` and `[death-probe]` push markers for these pauses. It starts from the verified original signed build 55 and upgrades without uninstalling or clearing. The [probe script](../scripts/ci_room_probe.py) patches only a temporary git archive. The ordinary candidate debug APK matched the prior run byte for byte. DEX scanning found the marker only in the temporary APK. No app source changed. No APK was uploaded. Release builds were not run.

For each fixture, [the driver](../scripts/signed_upgrade.py) starts the launcher, checks a receipt from the blocked database thread against the live PID, then force-stops the package and confirms process absence. Receipt fields are phase, transaction status, initialized/imported/revision, non-null goal count and PID. Host SQLite independently reads copies of the stopped database and WAL, checks integrity, schema identity, columns, rows and entries. Preferences are compared byte for byte.

| Stop point | Populated PID | Archived-only PID | Durable state after death |
|---|---:|---:|---|
| After schema SQL and settings insert, inside migration | 8262 | 6519 | v1, original identity, no added column or settings table |
| Room onOpen following schema commit, outside transaction | 8364 | 6650 | v2, initialized, import pending, revision 0 |
| Inside import after marker and goals written | 8446 | 6751 | v2, pending, revision 0, no committed goals |
| Ordinary candidate retry after same-version replacement | 8600 | 6918 | v2, imported once, revision 1, unchanged on cold restart |

The populated import receipt saw two goals and revision 1 inside the interrupted transaction. Both vanished on rollback. Both returned on retry. Independent log comparison found identical ordered original columns and dated history in all six snapshots per fixture, identical gap and post-import-kill snapshots, and identical successful and cold snapshots. Duplicate Read rows remained distinct, weekly goals were 5 and 3 on IDs 3 and 4, and Dusk and bead numbers survived. The archived-only profile stayed empty. Cancel, edit, decrement, drag, archive and explicit disposable reset checks passed again.

## Remaining gates

These are process kills, not power loss. The final retry used the ordinary signed debug APK over the temporary build at the same version code. No paid entitlement was provisioned. Rapid pending writes, rotation mid-edit, large-history performance, paid entitlement continuity and physical-device behavior are still open.

---

## Earlier signed upgrade evidence

# Milestone 6 — signed in-place upgrade

**Candidate only. No merge or distribution. Physical Android unverified.**

[Run 51853447628](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51853447628) at [7bb6389](https://github.com/lfx3142000/habit-bead-portrait-app/commit/7bb6389358dab0f0f68114b93560ff47647db6d1) passed both disposable API 33 launcher scenarios, debug assembly, JVM tests, lint, schema comparison and 21 instrumentation tests. [Filtered job output](signed-upgrade.log) preserves the synthetic database comparisons and digests. Temporary artifacts contain [populated evidence](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51853447628/artifacts/17874448410) and [archived-only evidence](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51853447628/artifacts/17874469133).

## Provenance and method

The [workflow](../.github/workflows/signed-upgrade.yml) fetched [original build 55](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51807181710/artifacts/17857200866), verified its pinned ZIP digest and compared apksigner certificate digests. Both jobs used the same APK hashes. The test-only version code 1056 is a local override for this candidate, not the separate v1 CI build 56. No candidate APK was uploaded. After archive expiry a matching retained original is required.

The [script](../scripts/signed_upgrade.py) requires a new portraitSmoke emulator without the package. Each job starts build 55 from MAIN/LAUNCHER, builds its fixture by tapping through the app, stops it, then installs the candidate with adb install -r. No uninstall, clear or database injection between versions. Package UID stayed constant for each pair. SQLite snapshots include any WAL and pass integrity checks. The first attempt stopped at a premature PID lookup. The passing run waited for an actual process.

## Results

* Both candidate startup PIDs were force-stopped and confirmed absent. At that point each database was still v1. Relaunch with a different PID migrated it to v2. Reopening at 360 dp after 480 dp preserved snapshots exactly.
* Active order 1, 3, 4, 5 survived including a displayOrder tie and archived ID 2. Both Read rows remained distinct. ID 3 had one bead and a five-day goal. ID 5 had neither. ID 4 kept one bead on Dec 24 and two on Dec 25, 2026 (emulator dates), two active days and a three-day goal. Cancel retained all data. Dusk and numbers persisted. The legacy file stayed byte-identical even after subsequent edits and reset.
* Long press reduced two to one to zero. Tap restored one. Cleared the goal, edited the name, and observed drag order 1, 4, 3, 5. Archive cleared ID 4 history. Explicit reset on this disposable fixture produced new IDs 6–8 with no entries or goals. Dusk and numbers survived another cold launch.
* Deleting all three defaults on v1 produced three archived rows. Both candidate launches kept the rows archived and showed the empty state. A truly zero-row database was covered separately by the prior synthetic launcher fixture.
* DatabaseProvider supplies the single v2 owner. The entitlement getter remains read-only. No legacy tracker writer was found. AndroidManifest.xml registers only MainActivity. Dormant widget code uses that owner and separate widget configuration preferences. No home-screen widget was exercised.

## Remaining gates

The original run did not cover transaction kills. See the later interruption results above. Exception rollback and marker idempotence have separate instrumentation coverage. Rapid pending writes, rotation mid-edit, physical-device behavior, large-history performance and paid entitlement continuity on a real upgrade remain unverified. Keep the branch isolated. No change to the owner's installed build or main.

---

## Prior checkpoint history (superseded where noted)

# Candidate launcher checkpoint — do not merge or distribute

[Run 51811602558](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51811602558) tested a5ff8c4686a5a4e1e9a94cb5507f9fcdd6e7ae4c. Debug assembly, JVM tests, lint, pinned schema comparisons, 21 API 33 instrumentation tests and both [launcher scenarios](../scripts/candidate_ui.py) passed. [Evidence 17858976364](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51811602558/artifacts/17858976364) contains test logs, XML, screenshots and the schema. No APK was uploaded.

## Current consumer inventory

* MainActivity → HabitBeadsApp in AppTheme.kt → HabitTrackerScreen, Options and WeeklyGoalRow. The candidate DatabaseProvider holds one process owner and one deferred repository open with application context. The owner serializes accepted commands and publishes committed Room snapshots. Activity recreation does not own writes. A failed open does not fall back to v1.
* The tracker sends add, edit, move, archive, relative bead adjustments, goal, display and explicit reset commands. The UI reads persisted theme, number toggle, goals and active history from a common snapshot. DateHelpers.kt still counts distinct dates. The old HabitRepository and v1 entities remain for reference and fixture coverage. No live provider opens v1. AppPreferences.kt retains the read-only entitlement getter and pure key helpers. Only the importer reads legacy restorable values.
* AndroidManifest.xml declares only MainActivity. HabitWidgets.kt has dormant Today, SingleHabit and WeeklyStrip providers, a configuration activity and an action receiver. Their reads and relative adjustments now use the same owner. WidgetConfigStore retains separate widget-only preferences. No widgets were registered or tested on a home screen.

## Observations and remaining gates

At 480 dp the disposable launcher added SmokeHabit, logged two beads on one date, showed one active day, set a three-day goal, selected Dusk, enabled numbers and canceled erasure. A separate force-stop and 360 dp launch preserved both beads, the goal and display settings. SQLite settings stayed Grape/true, initialized and imported, revision 8. No legacy tracker preference file appeared. An empty v1 SQLite fixture generated from pinned 1.json then launched twice at 360 dp with zero habits and revision 1. An isolated repository test separately exercised explicit reset, stale IDs, default rows and display retention.

This is not an in-place APK upgrade. Before merge, test installation over a populated signed v1 APK, process death during upgrade/import and pending writes, rotation during edits, and the complete UI edit, reorder, archive, decrement and goal-clearing flows. Verify entitlement continuity, error recovery and performance with larger histories. The current owner reloads a full snapshot per command. Keep the candidate off owner devices.

## Historical checkpoints (before UI wiring)


Do not merge or distribute this checkpoint. [Run 51809392846](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51809392846) at 66907784beab33814768e68a2901ebc13fc591d8 passed debug assembly, JVM tests, lint and 13 Android tests on a disposable API 33 emulator. [Test evidence](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51809392846/artifacts/17857689373) contains no installable build.

The main source set now includes [CandidateDatabase](../app/src/main/java/com/habitbeads/app/data/candidate/CandidateDatabase.kt). The live DatabaseProvider and all consumers still use v1. Only isolated tests and the unwired candidate repository invoke openCandidate. The candidate builder registers the additive migration and fresh callback. It waits for import before returning a handle and closes on failure. The pinned v1 JSON stayed unchanged. The [generated candidate schema](../app/schemas/com.habitbeads.app.data.candidate.CandidateDatabase/2.json) matched ProposedV2Database/2.json byte for byte. The generated identity is e6fb4a9ce5be2e99b8327fbdfa1d520c. Additional insert and update triggers restrict the settings ID to 1. No settings deletion API exists.

An upgraded file starts initialized even with zero active rows. A fresh file stays uninitialized pending seeding. Import reads only theme_choice, show_bead_numbers and weekly_goal_<active ID>. Invalid display values use Warm and false. Invalid or absent goals remain null. The Room transaction checks legacyImported, writes valid goals, updates display settings and advances revision from 0 to 1 with the marker. Later calls exit before reading preferences. Schema upgrade and preference import are separate recoverable commits.

[Candidate tests](../app/src/androidTest/java/com/habitbeads/app/data/candidate/CandidateImportTest.kt) cover active duplicates in display order, repeated counts, stale and archived IDs, empty and all-archived files, invalid types and ranges, and both premium sentinel values. They inject failure after the marker write before commit, check rollback, retry with four callers sharing a handle and verify exactly one commit. Reopening after commit and changing synthetic legacy values does not replay import. The other eight tests cover the pinned baseline and schema rehearsal.

## Integration gate

The tests use private synthetic preference files. The marker serializes Room transactions, but cannot prevent concurrent edits to legacy preferences. Before connecting the real provider, stop old writers, centralize opening and publication, route all readers and writers together, verify repository seeding and deliberate emptiness through the app. Verify actual process death before and after commit, full in-place APK upgrade, launcher and widget paths, ordering and display changes across restarts, and entitlement isolation. No process was killed during these tests. No live preference file was opened.

## Candidate repository checkpoint

[Run 51810422084](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51810422084) verified commit 35da2bc3c08e2c625dafcc3e6328372ed1a8bc1b on API 33. All 20 instrumentation tests passed, including seven [repository cases](../app/src/androidTest/java/com/habitbeads/app/data/candidate/CandidateRepositoryTest.kt). Debug assembly, JVM tests, lint and the unchanged schema comparison passed. [Evidence 17858715683](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51810422084/artifacts/17858715683) contains test reports only.

[CandidateRepository](../app/src/main/java/com/habitbeads/app/data/candidate/CandidateRepository.kt) owns its handle. Open completes import then checks initialization in another transaction. Fresh import advances revision to 1 and first seeding to 2. A crash between them leaves seeding pending. Migrated empty and archived-only fixtures stay empty after reopen. Last-row deletion never triggers defaults. Explicit reset is separate and uses generated IDs. Dates and counts remain per habit and local date. No aggregate progress is stored.

Each command checks current state inside a serialized transaction. A change increments revision once, including a multi-row reorder or archive. No-ops and rejected commands do not. Close drains the current transaction and rejects subsequent commands on that handle. The caller must still ensure a single shared owner and stop old UI and widget work before switching. Entitlement uses the existing read-only preference getter. Display settings, goals and history use Room.

Tests verified 24 concurrent increments then 24 decrements yielded nine changes in each direction and no remaining entry. Concurrent free adds stopped at five. A synthetic SQLite trigger aborted the revision update after an archive, leaving the full prior snapshot unchanged through reopen. These are fixture checks. The explicit reset command, paid-path UI, cross-process shutdown, actual process death, launcher upgrade and widget handoff were not exercised. The live provider and UI remain on v1. Do not merge or distribute.
