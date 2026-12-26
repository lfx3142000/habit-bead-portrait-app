# Continuing a bead log across checkpoints

[Source 01fe42a](https://github.com/lfx3142000/habit-bead-portrait-app/commit/01fe42aca126745a5368effec06b01b657663651) on backup-review-m8 passed [run 51933458496](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51933458496) with assembly, JVM tests, lint, unchanged app Room schema checks and 68 connected API 33 tests with zero skips or failures. The separate PendingTapTest driver is excluded. Host-driven tests ran in addition to the connected suite. [Permanent selected log](segment-verification.log) · [Temporary evidence 17906662320](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51933458496/artifacts/17906662320).

## Private candidate format

The old 4,096-row rejection is replaced by a 4,096-change segment. There is no fixed segment-count limit. This changes the isolated authority's SQLite user_version to 3. A version 1 or 2 experiment is refused without fallback or deletion. There is no migration of live Room data, change to the portable format, or launcher handoff. The 32-generation switch limit and existing snapshot, safety space and revision bounds remain. Continuing a log consumes no new generation or activation epoch.

At the boundary the owner appends the ordinary change and stores the resulting full HBSF image in ordered segment_parts of up to 64 KiB each. Each part identifies the generation epoch, ending revision, last change stamp, checkpoint stamp and ordinal. The checkpoint stamp includes the generation UUID and epoch, ending revision, a domain separator, the prior chain stamp and the SHA-256 digest of the exact image. The same transaction validates the projected bytes, advances the singleton head to the checkpoint stamp and verifies the selection. The next bead uses that stamp as its prior link. An ordinary tap outside the boundary only appends a change and advances the head.

The base, all older log rows and every checkpoint remain append-only. SQL guards reject changes to protected rows. Generation switches still seal the previous selection and link the new generation to its exact stamp. Before acknowledging a bead the owner closes the transaction, syncs the directory and reads back the committed head. An uncertain failure retires the handle. The caller must reopen before deciding what happened. It must never resend automatically.

The cold verifier reads consecutive batches by revision. For each complete segment it validates every change against the previous image, encodes the resulting state, compares all checkpoint bytes and independently decodes them. Missing, out-of-order or surplus parts, orphan records, inconsistent heads, broken chain links or mismatched access prevent use. A warm verifier rehashes the full prefix before relying on its previous semantic validation at the same anchor, identity and access. A short tail remains replayable against the latest verified image. A cached match cannot authorize a new head by itself. The running owner also checks the last acknowledged stamp.

This bounds the number of changes materialized for replay at a time. It does **not** bound accumulated storage, total read cost or cold verification time. Every open still validates the retained history. Protection against a coherent rewrite or loss of the entire private directory remains outside the digest model.

## Test method

The ordinary API 33 debug build uses TrackerOwner.adopt, RecoveryOwner.open, confirm, adjust and prepareUndo on a disposable synthetic tracker. The source has duplicate names, a goal, explicit order, archived history, a stored zero and sequence 105. Two earlier RecoveryCatalog seals and the original Room image, preferences XML and bootstrap identity are compared byte for byte. The active imported tracker has 20,000 dated entries for the timing run and 3,000 for fault tests.

To put the test near each boundary, a test-only helper inserts independently encoded, alternating synthetic rows and advances the fixture head in a bulk transaction. It seeds changes 1–4,094 and 4,121–8,190. These are fixture setup, not timed owner calls. The real owner performs changes 4,095–4,120 and 8,191–8,193. The measured burst submits 24 alternating increments and decrements to the same date. A separate SQL reader checks both unchanged bases, UUIDs, revisions, dates, before and after counts, fixture timestamps, each checkpoint and the final image. The final inspection runs in another PID.

A separate temporary archive adds process barriers and SQLite page ceilings. These probes are absent from the measured build. Process termination means a host-confirmed force-stop and two distinct restart PIDs, not power loss.

## Results

The ordinary debug build crossed two boundaries under the same generation UUID and activation epoch 2. Fresh PID 7555 recovered 8,193 changes, revision 8,194 and both verified checkpoints. The independent reader matched the expected full image and both bases. It checked the original Room capture, catalog seals, archived and zero history, preference XML and high-water sequence. Six controlled damage cases refused open, covering missing parts, corrupted data, wrong prior or checkpoint stamp, modified old history and a stale head. Undo returned to the original under epoch 3. Switching back under epoch 4 retained the edited revision and matched the full image after another open.

| Stop point | Killed PID | Two fresh PIDs | Observed changes / checkpoints |
| --- | ---: | --- | --- |
| Before boundary append | 9370 | 9439, 9480 | 4,095 / 0 |
| All checkpoint parts inserted before updating head | 9521 | 9592, 9632 | 4,095 / 0 |
| Updated head validated inside transaction | 9672 | 9742, 9782 | 4,095 / 0 |
| Commit closed before final sync and readback | 9836 | 9906, 9946 | 4,096 / 1 |
| Readback complete before owner acknowledgment | 9986 | 10056, 10096 | 4,096 / 1 |

The new capacity test limited only the disposable authority to 1,482,752 bytes in 4,096-byte pages. An actual SQLiteFullException during the boundary operation retired the owner. Immediate inspection and two fresh processes verified 4,095 changes and zero checkpoints. No automatic retry or duplicate occurred. A closed transaction can have committed before a caller receives acknowledgment. Reopen and refresh before taking any further action.

Including adoption, switch, ordinary edit and undo regressions, the two host drivers verified 23 terminations and 46 fresh inspections, plus four SQLite capacity failures and eight additional fresh inspections. These are controlled page limits, not filesystem exhaustion or a power-loss test.

## Performance

| Service operation | Elapsed |
| --- | ---: |
| Open at 4,094 changes | 1,372 ms |
| Change 4,095 | 536 ms |
| Change 4,096 including first checkpoint | 1,381 ms |
| First completion of 24 queued calls | 593 ms |
| All 24 queued calls | 12,624 ms |
| Open at 8,190 changes | 1,667 ms |
| Change 8,191 | 764 ms |
| Change 8,192 including second checkpoint | 1,096 ms |
| Change 8,193 | 803 ms |
| Fresh-process reopen at 8,193 | 2,338 ms |

The two-generation ledger occupied 4,833,280 bytes. Measurement PID 7147 reached 287,716 KiB peak RSS and the fresh inspection reached 533,784 KiB at reopen, approximately 521 MiB. These are process high-water marks from /proc/self/status including Android and the instrumentation process. They do not isolate heap allocations attributable to the log. The unchanged four-generation short-log benchmark completed six queued calls in 690 ms, the first in 67 ms, and reopened in 4,827 ms. Peak RSS was 469,988 KiB in measurement and 431,132 KiB in inspection. The workloads differ in generation count and log length. These single-run debug-emulator observations cannot predict touch-to-render latency or physical phone memory use.

## Decision

The former refusal at change 4,096 is resolved for the isolated service. Keep the launcher disconnected. Six or 24 queued calls are not a sustained daily usage study. The 24-call burst averaged 526 ms per completed write. All retained row hashes and checkpoint bytes are still scanned on warm reads, so total cost grows. Profile cursor windows, digest allocations, projected copies and Room scratch reconstruction before changing memory policy. Verify longer histories and a lower-memory device. Preserve validation and all prior records in any optimization.

Storage remains finite. If the private space reserve cannot be maintained, commit refuses with a storage error. A real write failure retires the session. There is no owner-facing recovery UI here. Partial adoption repair, lost access handling, large-data responsiveness, physical power-loss testing, full editor integration, explicit switch confirmation, signed upgrade from build 58 and physical device QA remain separate gates. No live restore, main integration or release.
