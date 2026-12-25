# Room v1 baseline for local backup

[Android run 51807181799](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51807181799) ran three instrumentation tests on a new disposable API 33 emulator at d502c89e575461134c66b5add5ca6feffccd470b. [Build 55](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51807181710) passed assembly, JVM tests and lint. The debug APK is artifact 17857200866.

## Schema provenance

[1.json](../app/schemas/com.habitbeads.app.data.HabitBeadsDatabase/1.json) is the unedited KSP output of Room 2.6.1, captured from the workflow's JSON-escaped ROOM_EXPORT line. SQLite user version is 1 and Room identity is `c1b6373cc449554e9a4f02469c2b0b10`. The workflow compared generated HabitBeadsDatabase_Impl.java against a clean build of pre-export commit 7ce8464c4bea883970e2ece005190bafa930905d. Both had SHA-256 `c99697f7debdb47b02719e737dd005d23657054651223f7a9f1e062197e74b37`.

## Reproduction

Run **Room v1 baseline** manually on the standard public GitHub runner. It builds the debug app first to emit the schema, then packages schemas as test assets and runs connectedDebugAndroidTest. The [test](../app/src/androidTest/java/com/habitbeads/app/data/RoomV1BaselineTest.kt) regenerates isolated files from scratch. Only use a disposable emulator. The pinned implementation comparison is specific to v1. Preserve 1.json unchanged before any future version bump.

Each case opens one database created directly by Room and another created from 1.json by MigrationTestHelper. Both pass version, master identity, integrity, row count, DAO and preference assertions on initial open and reopen.

* Active rows share a name and sort as IDs 41 then 7 despite reverse insertion. Goals are 2 and 5. Counts are 9 and 2 across two dates for 41 and 3 on the same leap day for 7. ID 81 is archived.
* Empty has zero physical rows. Archived-only retains ID 81 with zero active rows. Both stay empty at the DAO boundary.
* Each isolated preference file uses legacy keys for Grape, bead numbers, a stale goal for 999 and premium_unlocked. The sentinel is true in the empty case and false elsewhere. All preferences must compare unchanged. Entitlement must never be copied into Room or backup data.

## Original baseline limits

No schema upgrade, preference transfer, process death or UI seeding is exercised. The repository still seeds defaults on empty active results. A v1 database alone cannot distinguish deliberate emptiness from a never-initialized database. Future migration tests must retain the v1 fixtures, assert the destination lacks entitlement data, verify only valid active-ID goals migrate, and cover crash recovery and intentional emptiness separately.

## Isolated v2 rehearsal

[Run 51808335842](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51808335842) passed all eight API 33 tests at b31243b0f632ee0e7df1cd63107ac676a140156c. Three cover the original v1 baseline and five cover the proposed schema. The same workflow now runs both suites. [Build 56](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51808335896) passed JVM tests, assembly and lint. Its application database remains v1.

Room 2.6.1 KSP generated [2.json](../app/schemas/com.habitbeads.app.data.ProposedV2Database/2.json) from [ProposedV2Database.kt](../app/src/androidTest/java/com/habitbeads/app/data/ProposedV2Database.kt) in androidTest. The checked-in file reproduces the run's V2_EXPORT output. The test schema identity is `e6fb4a9ce5be2e99b8327fbdfa1d520c`. Neither the test callback nor the migration is registered in production. The workflow checked v1 JSON against Git and compared generated production database code with the pre-export build.

[ProposedMigrationTest](../app/src/androidTest/java/com/habitbeads/app/data/ProposedMigrationTest.kt) creates v1 SQLite files from the original 1.json and validates the upgrade with MigrationTestHelper against the generated v2 schema. Two subsequent opens check integrity, master identity and defaults.

* ALTER TABLE adds nullable weeklyGoal. All existing values start null. Entries are untouched. Row IDs, full original columns, active ordering, duplicate names, archived records, autoincrement sequence and repeated counts are compared before and after.
* Exactly one settings row is inserted with ID 1, Warm, bead numbers off, legacyImported false and revision 0. Initialized is true for every upgrade, including zero rows or only archives. Fresh v2 creation uses a callback and starts false. No sample seeding runs. The singleton is a fixed-key convention. The primary key alone cannot prevent another ID.
* An injected exception after both schema changes and settings insertion leaves v1 readable with its original identity and data, neither new column nor table, and a successful retry. This covers transactional exceptions, not abrupt process death.
* No legacy values are transferred. No entitlement field is present. The v1 preference sentinel tests run separately.

Before integration, enforce the single settings key on every writer, compare production-generated schema with this proposal, and rerun on real upgrade paths. Test interruption before and after one-time preference import, stale or archived goal IDs, entitlement isolation, revision updates, fresh seeding once and deliberate emptiness through launcher and widget reloads. Do not enable replacement until those checks pass.
