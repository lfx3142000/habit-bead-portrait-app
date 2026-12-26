# Recovery readiness on the isolated candidate

**The recovery service and test dialog passed the isolated checks. No phone build changed.** The app launcher still uses its ordinary tracker. Tests exercised the new owner with synthetic records, including interruption and a return to the previous tracker. There is no production recovery action.

| Candidate change | CI | Connected cases |
| --- | --- | ---: |
| [Profile and batch validation](https://github.com/lfx3142000/habit-bead-portrait-app/commit/761623498a4b83195ed520f5d54384f7decc1478) | [51935317146](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51935317146) | 68 |
| [Explicit repair and Cancel-first dialog](https://github.com/lfx3142000/habit-bead-portrait-app/commit/de3f5e1328b6aef890f966dbab92f77f3525727e) | [51935825958](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51935825958) | 71 |
| [Managed editor and exact-size reads](https://github.com/lfx3142000/habit-bead-portrait-app/commit/7c42b3ca336829ffa928c8818378d289765f7ed4) | [51937599474](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51937599474) | 73 |

All three passed assembly, JVM tests, lint, app Room schema comparisons, connected tests and additional host-driven probes. Counts are per run, not additive. PendingTapTest remains a separate excluded driver. [Final selected log](recovery-readiness.log) · [Earlier profiling logs](recovery-profiling.log) · [Temporary evidence 17908406755](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51937599474/artifacts/17908406755).

## What the final run proved

- Six interrupted adoption cases verified safe refusal, cancellation, explicit completion and exact cold reopen. The cases were marker, directory, schema, first image part, uncommitted transaction and the SQLite limit on initial adoption. Missing completed selections, changed originals, stale consent, changed access and competing owners did not authorize repair.
- The Android test dialog displayed totals, focused Cancel and dismissed without switching on Cancel, dialog cancellation and activity recreation. Explicit acceptance switched trackers. After a bead edit, cancelling undo retained the edit. Accepting undo restored the original, and switching back preserved the edit across owner close and reopen.
- Managed editor tests covered add, duplicate names, reorder, rename, notes, color restrictions, weekly goals, theme, numbers, archive, logical reset, stale commands, no-op handling, the free limit and the preservation of prior generations. They checked hidden history, a zero row, sequence, preferences and mixed bead/editor revisions. A synthetic abort rolled back the edit. Damaged inactive editor data prevented reopen.
- 27 host-verified force-stops produced 54 independent inspections. These included the original adoption, switch, undo, bead and segment tests plus four editor stops. The editor row and precommit stops retained the prior goal and revision 2. The postcommit and post-readback stops recovered the new goal and revision 3 exactly once. The corresponding killed PIDs were 12446, 12586, 12725 and 12868.
- Five real SQLiteFullException cases tested adoption, switch, bead, editor and checkpoint transactions, followed by ten fresh inspections. The editor case used a 225,280-byte page ceiling in an isolated database. These tests did not fill a filesystem or simulate power loss. Six corruption cases per long-log trial were checked with both a warm verifier and a cold open.

## Measured outcome

| Final service measurement | Trial 1 | Trial 2 |
| --- | ---: | ---: |
| 450 rows, first of six writes | 18 ms | 15 ms |
| 450 rows, six writes | 148 ms | 82 ms |
| 450 rows, cold reopen | 146 ms | 107 ms |
| 20,000 rows, four generations, first of six | 138 ms | 52 ms |
| 20,000 rows, four generations, six writes | 725 ms | 331 ms |
| 20,000 rows, four generations, cold reopen | 2,281 ms | 737 ms |
| Long log, first of 24 writes | 165 ms | 138 ms |
| Long log, 24 writes | 3,464 ms | 3,522 ms |
| Long log, cold reopen at change 8,193 | 1,267 ms | 1,374 ms |
| Long log, process peak at cold reopen | 226,688 KiB | 227,260 KiB |
| Long log, cumulative allocation over 24 writes | 555,056 KiB | 555,024 KiB |

The previous [segment run](SEGMENT_VERIFICATION.md) recorded 12,624 ms for 24 writes and 533,784 KiB peak at cold reopen. This checkpoint's first profiling run measured 6,519 / 4,932 ms and 1,128,912 / 1,129,520 KiB of cumulative allocation for those writes. The second measured 6,764 / 3,590 ms and 1,131,520 / 1,132,672 KiB. That repeatable allocation cost motivated sizing each image once in the same read transaction. This avoids a growing byte buffer and its final full copy. The final runs allocated about half as much cumulatively. Time and process peaks remain variable. The highest recorded RSS in the separate final four-generation access-loss inspection was 318,956 KiB. Do not treat the long-log result as a universal memory ceiling.

## What changed

The long-history path used to allocate a change object, several strings, a fresh SHA-256 implementation and a BigInteger for each sealed row on every selection check. During a single tap these checks happen before writing, within the transaction and again on readback. Reopening also rebuilt Room with a fresh argument array and boxed values per entry.

The candidate still reads the complete retained history. On the first validation it checks every link and reconstructs each checkpoint. Within the same SQLite transaction it fingerprints the confirmed prefix in ordered batches of 256 records. Every subsequent warm read recomputes that fingerprint from the actual typed fields. Text is hex encoded to preserve separators and embedded bytes. Every checkpoint image is still read, hashed and checked against its prior stamp. Each segment's first prior link must match the previous verified checkpoint. The shortcut is confined to the same owner, original digest, identity, epoch and access. An unexpected fingerprint, broken checkpoint or anchor mismatch stops the operation. No database-supplied digest alone can authorize reuse. Unsealed changes still follow the individual replay path.

Generation also reuses thread-local SHA-256 state and preserves the exact previous unpadded stamp encoding. Date validation checks ASCII digits, separators and calendar bounds without allocating a matcher or substrings. Strict UTF-8 decoding remains in place for non-ASCII data. The projection avoids a temporary key pair per history entry. Scratch reconstruction binds each entry to one compiled insert statement, then recaptures and compares the whole image. The authority format stays at version 3. No history or protected image is pruned.

## When setup stops

The original tracker is still present. A new first adoption now syncs an intent in the existing private enrollment marker. This is the exact initial generation stamp, binding the working UUID, epoch, revision and full image digest. Completion appends a receipt. An older empty marker can open an intact authority but cannot authorize a repair. A committed initial selection that outlived its caller can reopen from SQLite. Before the first subsequent write, any outstanding receipt is finished only against the exact verified initial selection.

RecoveryEntry first tries the verified managed owner. It can offer to finish interrupted setup only when the pending stamp matches a fresh read-only capture of the original under the existing process lock, with the correct Room identity, integrity, foreign keys, data version, settings, history, sequence and current access. The private destination must be absent, an empty directory, or a valid empty schema with the expected triggers and no selected or retained rows. It reconstructs the full image independently. Cancel consumes the offer. Confirmation reacquires the lease, rechecks the exact original, destination and access, and performs the normal transaction and committed readback. The app must refresh after an uncertain outcome. It never automatically submits an interrupted command.

A changed source, missing completed selection, damaged evidence, unusable original, or unsupported state blocks the offer. A missing access prerequisite has a separate explanation. The owner can retry after access returns. No entitlement is written. There is no free-mode fallback that drops protected Pro history. This policy preserves records but does not provide ongoing tracker access while the prerequisite is missing.

## Scope

The dialog exists only in the Android test APK. A disposable owner supplies the summaries from two reconstructed trackers, with active and archived counts and the number of history records. The activity supplies the Android window. Its real DatabaseProvider and Options are not wired to this experiment. Tests interact with Android buttons and cancellation callbacks. They are not evidence of physical touch ergonomics, accessibility service behavior or a full picker-to-restore launcher journey.

## Managed editor

The isolated owner now accepts add, name/notes/color changes, reorder, weekly goal, palette, number display and explicitly confirmed archive and reset commands. Commands are internal. The real launcher's controls remain on the ordinary tracker. Confirmed operations are only invoked on disposable fixtures here. Before shipping, the actual UI must obtain the user's explicit confirmation before submitting either destructive command.

Each request carries the exact working session and displayed revision, with a fresh access check inside the owner queue. A stale command fails even if its numeric habit ID is valid. The existing repository executes the command in a newly reconstructed scratch database. Its normal validation, entitlement checks, archive behavior, timestamp rules, sequence management and revision increment apply. A no-op creates no checkpoint. A successful edit is reconstructed and verified again before commit.

Infrequent non-bead changes use an immutable full-state checkpoint. The optional editor_parts table and its guards are created transactionally with the first such change. There is no app Room schema change or new activation epoch. Each stamp binds the preceding head, generation, revision and image digest. The validator reads consecutive ranges of beads between editor revisions and requires every range to end at the matching predecessor. It checks all part counts and links, including inactive trackers. Earlier images remain protected through archive and logical reset. The previous generation is still the undo destination. The user_version remains 3. A reader that cannot interpret the added table cannot validate the changed chain. No downgrade compatibility is claimed.

This is a deliberate storage tradeoff. Many metadata edits on a large tracker can add many full images. The separate bead path keeps its incremental records and 4,096-change segments. Before connecting the launcher, measure a realistic edit-heavy trace and make storage costs clear. No automatic compaction or deletion is included.

## Measurement protocol

The ordinary debug APK ran two trials on a disposable API 33 x86_64 emulator for each workload. The daily proxy contains 450 dated records. The large fixture holds 20,000. Each uses the same four-generation script, including import, undo, redo, six queued increments and one decrement. The long-log workload uses 20,000 entries and a synthetic bulk prefix as described in [the segment gate](SEGMENT_VERIFICATION.md). Only owner calls are timed. Its burst has 24 alternating changes immediately past the first checkpoint. The separate cold inspection reopens after change 8,193.

Times are elapsed milliseconds for service calls. They exclude display rendering and package startup. VmHWM is the whole Android process peak RSS in KiB, including instrumentation. Allocation deltas come from the ART bytes-allocated counter across each operation, not the amount simultaneously resident. Two measurements on a hosted emulator do not predict a physical phone. The earlier 521 MiB and 12.624 s observations were single measurements on a different runner.


## Shortest path to a signed private beta

1. Connect the existing review picker to a single managed owner on the isolated branch. Pass the exact immutable reviewed input and current session into confirmation. Bind every editor, draft, export, pending picker result and observer to that owner. Wire the Cancel-first screen and blocked-state messages, including confirmation for archive and reset. Never allow a legacy writer or a saved tap to run after a switch.
2. Run the actual launcher journey on synthetic data with restart and interruption, including a real local file, a changed selection, access loss, undo after edits, narrow screens and enlarged fonts. Include repeated metadata edits on a large tracker. Profile growth and latency before choosing a more compact edit representation. This run did not benchmark an extended sequence of metadata edits.
3. Verify the exact signed build 58 in-place update, package, version, signer, UID and data on disposable fixtures. Repeat the release-candidate flow and check a physical Android phone before private delivery. No merge, distribution, Play changes or widget implementation occurred here.
