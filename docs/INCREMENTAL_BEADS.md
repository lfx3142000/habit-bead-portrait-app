# Incremental bead writes · isolated milestone 8

[Source fa8b402](https://github.com/lfx3142000/habit-bead-portrait-app/commit/fa8b402f19bb50f728414f2d693152a1517ecc89) passed [CI 51931577119](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51931577119) on backup-review-m8. Assembly, unit tests, lint, Room schema comparisons and 68 connected tests completed successfully on an API 33 emulator. The connected suite excludes the separate PendingTapTest driver. Host probes ran separately with explicit arguments. [Selected permanent log](incremental-beads.log) · [Temporary test evidence 17906116274](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51931577119/artifacts/17906116274).

## Storage and acknowledgment

Only the private candidate authority changes. New disposable adoptions create SQLite user_version 2 inside the existing activation directory. An older experimental user_version 1 authority fails closed. There is no conversion, reset or automatic fallback. This is independent of the unchanged app Room v2 schema. No managed handoff is exposed by the launcher.

- The HBSF parts and original generation stamp form the immutable base. Update/delete triggers now protect even the selected base and its log. The only managed mutation here is a one-bead adjustment. Each successful adjustment inserts one bead_changes row and advances the singleton head in the same FULL synchronous SQLite transaction. Switching still creates a distinct verified base, referencing the previous final stamp. All earlier images and logs remain.
- A change binds UUID, epoch, consecutive revision, previous stamp, active local habit ID, canonical date, old and new counts, and wall-clock milliseconds. A domain-separated SHA-256 digest covers the preceding stamp and mutation fields. The stamp includes the identity and revision. Access is a live prerequisite, never a stored entitlement. Digests detect inconsistency. They cannot defend against an actor able to rewrite all state coherently.
- RecoveryOwner captures access at submission, serializes on the existing mutex and requires the original live session. It checks the last acknowledged stamp before deriving the next change. The transaction rechecks the head, generation and access, verifies the inserted change and updated head together, then checks cancellation. Only after commit, close, directory sync and independent committed readback does the owner advance its in-memory key and report success. An uncertain persistence error retires the handle. No background command is replayed on restart. A process can die after commit and before its caller receives acknowledgment. Callers must refresh, never blindly resend.
- Generation.Verifier rereads every base and log and checks part count, identity, digest chain and head. One decoded active base and compact validation results for prior generations are scoped to the leased ledger. A changed base, access or chain invalidates reuse. The projection looks up original entries in sorted order and tracks only touched cells. Replay verifies actual before counts, calendar dates, active IDs, one-step changes, entry capacity and revision limits. An untouched physical zero stays present. Decrement from one removes the entry. Snapshots, switching and reopen materialize the full image, including excluded history, metadata, settings and sequence. Reopen verifies current and immediate rollback images through fresh Room reconstruction.

## Test boundaries

The service entry points were TrackerOwner.adopt, RecoveryOwner.open, adjust, prepareImport, confirm and prepareUndo. The ordinary APK ran against isolated synthetic roots and the same 20,000-entry four-generation workload as [the previous gate](ADOPTION_RELIABILITY.md). A second reader independently reduces raw SQLite changes over immutable parts and compares ordered images and identities, including a fresh-process inspection. The probe build is a separate temporary git archive. No real user, purchase, shared storage destination or launcher restore workflow was involved.

The differential test runs the prior Room adjustment path and the incremental owner from the same image. It compares complete encoded images after each operation, allowing only the touched entry timestamp to differ between executions and bounding it to the actual call. It covers a stored zero, removal at zero, cap nine, repeated taps, leap dates, invalid dates, stale or archived IDs and invalid deltas. Corruption tests bypass triggers solely on closed disposable fixtures. They damage or remove rows and alter IDs, epochs, revisions, prior links, habit, date, count, timestamp, digest and head. Other cases exercise stale replay, cancellation inside the transaction, SQLite trigger abort, lost access and returned byte-array mutation.

## Interruptions and controlled failures

The host verified 18 actual terminations and 36 independent restart inspections. Nine occurred during first adoption. The second nine covered stage, switch, edit and undo. Each row below used the same imported count of three and an attempted increment. The inspections checked the projected count as well as the underlying immutable base and raw change record count.

| Stop point | Killed PID | Inspection PIDs | Result on both inspections |
| --- | ---: | --- | --- |
| Row inserted, head still old | 9534 | 9589, 9629 | Count 3, no row |
| Head updated and validated, transaction still open | 9669 | 9725, 9766 | Count 3, no row |
| Transaction closed, before final sync and readback | 9806 | 9861, 9901 | Count 4, one row |
| Committed readback complete, before owner acknowledgment | 9941 | 9997, 10037 | Count 4, one row |

After undo, epoch 3 contained the original and epoch 2 still held its three-bead base plus the fourth bead in its protected log. No replay was needed. The host also verified three actual SQLiteFullException cases using transaction-local database growth limits and six fresh inspections. Initial adoption blocked at 45,056 bytes. Switch and edit rolled back at 126,976 bytes. The edit test forces allocation after the ordinary append and head update, inside the same transaction. The old head and images survived. This does not simulate all filesystem or power failures.

## Observations from the ordinary debug build

These are single measurements on different GitHub-hosted runners using the same workload. They are service times, not touch-to-render timings or phone guarantees. Memory is the process-wide VmHWM in KiB, including the Android runtime, fixture and instrumentation.

| Measurement | [bdde2b4](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51930019022) | fa8b402 |
| --- | ---: | ---: |
| Adoption | 1,600 ms | 1,711 ms |
| Initial managed open | 851 ms | 1,545 ms |
| One-generation read | 5 ms | 30 ms |
| One-generation increment | 1,178 ms | 78 ms |
| Stage import | 7,420 ms | 7,514 ms |
| Switch commit | 329 ms | 280 ms |
| Undo including preparation | 5,689 ms | 4,710 ms |
| Redo including preparation | 3,785 ms | 6,367 ms |
| Four-generation read | 27 ms | 26 ms |
| First completion in six queued increments | 3,133 ms | 246 ms |
| All six increments | 12,122 ms | 1,075 ms |
| Four-generation decrement | 2,154 ms | 163 ms |
| Four-generation cold reopen | 4,073 ms | 2,963 ms |
| Measurement peak RSS | 339,692 KiB | 289,780 KiB |
| Fresh inspection peak RSS | 270,436 KiB | 382,976 KiB |

The starting image was 560,226 bytes across nine chunks. The final ledger occupied 2,301,952 bytes. Burst completion times were 246, 634, 793, 877, 973 and 1,075 ms. Four retained generations had 1, 0, 0 and 7 change records. The last tracker reopened with count 6 and revision 8 after six increments and one decrement. Missing access to a retained Pro-only generation refused open, and restoring the simulated access reopened the exact images. The benchmark recorded higher peak RSS during inspection and slower staging and redo. Do not extrapolate the improved burst timing to long logs.

## Remaining gates

- The private log blocks a new change at 4,096 records per generation. No pruning or compaction exists. Reads still inspect all generations and replay grows with history. Measure near-limit logs, sustained rapid edits and memory under pressure. Design a separately verified retention and checkpoint policy before enabling this for normal use.
- Only the bead command is incremental. Reconstructing the whole image still costs seconds at cold open and during switches. Resolve staging latency, cold memory and access-loss recovery. A partial adoption still requires an explicit repair path.
- Recheck long-running cancellation, actual filesystem failures, upgrade and downgrade handling. Integrate all remaining managed writers, observers, owner-visible confirmations and UI only under a separate gate. There was no signed build 58 upgrade, physical phone test, launcher restore action, widget, release or main change in this checkpoint.
