# Working tracker ownership · milestone 8 candidate

[Implementation d1b001c](https://github.com/lfx3142000/habit-bead-portrait-app/commit/d1b001ce3f86d367acdf3168b21b82ad99547f2f) on backup-review-m8. [Run 51907583695](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51907583695) passed assembly, JVM tests, lint, schema comparison and 57 connected API 33 cases with zero failures or skips. [Selected log](working-owner.log) and [temporary evidence 17897065505](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51907583695/artifacts/17897065505). The connected suite excludes the separate PendingTapTest driver. Probe methods are idle without their host arguments. The owner probe ran separately through MainActivity.

## Implemented boundary

CandidateRepository acquires WorkingLease before Room open, import or seeding and holds it through Room close. A process-local registry rejects same-root contenders before a second lock descriptor opens. This matters because closing a second descriptor can release POSIX process locks. FileChannel.tryLock provides the cross-process advisory lock. The repository checks validity and file identity on transactions and checkpoint capture. Open failures release the lease. A competing owner cannot silently fall back to another tracker. Direct access outside this cooperative owner is outside the lock's protection.

The private no-backup identity record uses AtomicFile, a format version, database name, random working generation ID, initial activation epoch 1 and an integrity digest. It contains no habits or entitlement. Its epoch is independent of the recovery catalog and Room revision. No switch or increment is implemented. Reopening the same tracker keeps that identity but creates a new in-memory session. The lock file is retained. Its presence alone does not indicate a running owner.

The process owner never retargets its repository. Tracker snapshots carry a session. UI writes carry the originating session into the queue and check it when dequeued. Handle-local work remains tied to the original deferred. Closing invalidates the session, clears the published tracker and blocks late publication. Drafts and read-only comparisons reject a different or retired session even for identical habit IDs and revision. Compose state is scoped to the working identity. Export retains the interruption marker for the same generation. No new widget action or receiver is registered.

## Evidence

- Eight concurrent opens produced one winner. The tests reject old queued operations after a blocked callback, old and foreign session commands, stale drafts and reviews, and damaged identity metadata. A valid reopened handle logged normally.
- The isolated launcher run created a goal and two dated beads, sealed the snapshot and compared the full HBSF bytes and legacy preference XML. Owner PID 5459 refused a second open locally, then a second process PID 5598 received OwnerBusy against the same file. The host verified both PIDs disappeared after force-stop. It installed the ordinary build over the temporary build with adb install -r, without clearing data. MainActivity PID 5747 reacquired the lease with unchanged working identity and a fresh session, validated the snapshot, goal, preferences and prior checkpoint, then logged bead three and rechecked the checkpoint and preferences.
- The non-exported contender service exists only in the runner's temporary source archive. The normal build checks its DEX for the service symbol. The test used synthetic records only. This was a same-version regression, not the signed build 58 upgrade gate.

## Remaining work

The initial identity file is a bootstrap mechanism for one workspace. Before multi-workspace use, define a single durable activation authority and fail closed on missing or contradictory identity, catalog and working-file evidence. Never infer switch authorization from successful lock acquisition. Quiesce all accepted writes and detached IO, clear stale UI and picker callbacks, bind selections to the source and target identities and make generation and epoch changes atomic. Test actual activation and undo including stale events, process death, low space, preservation of edited generations and lost identity metadata. No live switching, restore, physical QA, signed build 58 update or main integration here.

[Milestone 9 widget plan](https://github.com/lfx3142000/habit-bead-portrait-app/commit/8f5212b7d2468b62f6d396374a6163b6fd3b0b4b) follows recovery within the existing ten milestones. The dormant widget code must not be enabled without verified durable bindings, entitlement and privacy checks.

# Candidate catalog interruption gate · no switch enabled

[Source bf60d22](https://github.com/lfx3142000/habit-bead-portrait-app/commit/bf60d22b919c0f8612b0674cedbf3108000c3479) and [run 51905519491](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51905519491). Debug assembly, JVM tests, lint, schema comparison and 53 connected API 33 tests passed. [Persistent phase/PID log](catalog-kills.log) and [temporary results 17895448697](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51905519491/artifacts/17895448697). The ordinary suite excludes PendingTapTest and host-driven probe methods are idle without arguments. Earlier run 51904748530 passed that suite but failed before the first barrier because the synthetic root had not been initialized.

## Real interruption evidence

The host starts only on a fresh portraitSmoke AVD with no installed package. scripts/catalog_probe.py patches a separate git archive in RUNNER_TEMP. The workflow checks the ordinary debug DEX for CatalogBarrierKt and checks the production source tree remained unchanged during the probe build. The injected waits and error are absent from the regular app. Test fixtures and marker logic live in androidTest. The real entry point here is TrackerOwner.sealCurrent through the owner queue, repository gate, image verification and RecoveryCatalog. No launcher control exists for this command.

For each UUID sandbox, scripts/catalog_kill.py matches the marker PID to the running package, force-stops it, checks PID disappearance and requires two distinct new processes. This is Android process termination, not power loss. Epoch 0 below means latest() rejected the incomplete first adoption. No epoch-zero checkpoint was created.

| Marker suffix | Exact pause | First adoption | Append |
| --- | --- | --- | --- |
| presync | After writing, before file fsync | 0 | 1 |
| synced | After file fsync before close | 0 | 1 |
| verified | After reopen, exact comparison, scratch reconstruction and root sync | 0 | 1 |
| directory | After catalog directory creation, before parent sync | 0 | n/a |
| schema | After schema and version, before directory sync | 0 | n/a |
| inserted | After INSERT and access check, before marking transaction successful | 0 | 1 |
| committed | After endTransaction, before handle close | 1 | 2 |
| readback | After directory sync, before final latest() | 1 | 2 |
| returned | After latest() matched, before append returned to caller | 1 | 2 |

Both restarts compare full canonical HBSF bytes against the pre-kill working snapshot, including IDs 7/41, archived history, counts 3/8, goal, timestamps, revision and sequence 103. App preference XML is byte-compared. Append cases additionally compare the original seal by its original filename and bytes. Images remain present even when uncommitted. No promotion, retry, deletion or success notification occurs. The second process then logs one bead through the owner and checks count 4 and exactly one revision increment. No live app or owner records were used.

The separate simulated ENOSPC at append image fsync aborts before publication and checks the prior checkpoint, working state and preferences. It does not exhaust a volume. Ordinary tests cover missing image, damaged catalog, missing directory with surviving seals, corrupted image, injected transaction abort, stale revision/epoch, closed handles and denied access. A null expected checkpoint previously allowed first adoption if the catalog directory disappeared despite surviving images. It now refuses any existing seal-prefixed evidence. This cannot detect removal of all evidence. A failed read is never permission to bootstrap. Preserve orphan files pending an explicit recovery policy.

## Working-generation binding · design only

Keep checkpoint identity separate from active working identity. Bind each command, edit draft, flow, review and confirmation to a random working ID and non-reused activation epoch. Use one process-exclusive owner. Drain accepted writes and invalidate later old-ID commands. Under the gate, revalidate revision, access and prior seal, then close and detach old handles before publishing any new selection. Verify a separate writable clone and retain the previous sealed generation. A durable selection transaction must record expected active identity, next identity and protected rollback identity together. Restart from the committed record only. Reject missing, conflicting or corrupted state without defaults, silent retry or automatic rollback. Require a new explicit confirmation for undo and seal later edits first.

Still open: cross-process ownership and races, missing-all-evidence detection, power-loss and real low-space behavior, orphan triage, clone activation and rollback, actual UI cancellation and fresh confirmation, separate signed build 58 update and physical QA. No change to the launcher, shared storage, entitlement or main.

# Interruption checkpoint · test-only local generations

[Run 51900586524](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51900586524) at [3782443](https://github.com/lfx3142000/habit-bead-portrait-app/commit/37824432f6188c0c3c00bddf392147c8ff2c8488) passed assembly, JVM tests, lint, schema comparison and 46 connected tests on disposable API 33, followed by 14 actual process stops and 28 fresh inspections. [PID and epoch log](generation-kills.log) · [temporary results 17893537989](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51900586524/artifacts/17893537989). The general connected suite includes the probe method idle without host arguments. PendingTapTest was excluded. No production source, launcher behavior, migration or main change. Approval and separate production safety gates remain necessary.

## Evidence

The host requires an uninstalled package on the dedicated portraitSmoke emulator. Each phase gets a fresh UUID sandbox including synthetic preferences. Android instrumentation writes a barrier marker and waits. The host matches the marker to the running PID, force-stops that package and checks the PID disappeared. Two independent instrumentation processes must report distinct new PIDs and the same expected persisted state. This exercises process death during open transactions, not power loss or a production startup path.

| Kill point | Selection on both reopens |
| --- | --- |
| Before staging, within row insertion, after stage close, after full recapture, during seal transaction, after seal, within selection transaction | Original, epoch 1 |
| After selection, empty selection, after selected DB reopen, during edited selection | Imported, epoch 2 |
| After edited selection, during undo | Edited, epoch 3 |
| After undo commit | Original, epoch 4 |

The catalog stores immutable image digests and a selection journal. Every selection updates one head by expected slot and epoch and inserts an event in the same SQLite transaction. Every inspection checks database integrity, exact journal history, singleton head, exact sealed set and the complete original HBSF digest including archived-only rows, hidden history, zero counts, timestamps, revision 72 and sequence 103. It independently compares regenerated import and edit images when sealed. The free empty case stays empty. Undo retains the second tracker's changed subtitle, count 8, timestamps and revision 2 as a separately sealed image. No inspection promotes a partial stage, adds an event or chooses defaults.

The test rejects repeated use of the original epoch after return, stale revision, access changes, a modified target and attempts to stage over an existing slot. The journal and digest tables reject normal UPDATE and DELETE statements. This is protocol protection, not filesystem immutability or tamper resistance. No durable confirmation token exists. A successful switch consumes its epoch. A failed or cancelled confirmation must still be discarded by any future UI.

A separate database capped at its allocated page count threw SQLiteFullException for a 64 KiB allocation. The original digest, selected head and event list remained unchanged. This real SQLite error was confined to a scratch file. It does not simulate every out-of-space point in staging, WAL, checkpoint or catalog commit. No device-wide disk filling was attempted.

## Simpler architecture to evaluate before production

Keep one selection history as the authority. Its highest committed epoch could replace the separate mutable head if a serialized transaction checks the expected latest event before appending. Retain protected snapshots only at explicit switches, not one full database for every bead. A normal working file would accept edits until the next confirmed switch, when it must be frozen, verified and retained. Undo must open an independently verified working copy rather than modifying a protected original. This refinement is untested and would need the same crash matrix, real writer quiescence, handle invalidation, low-storage tests and migration design. No automatic pruning. No local design covers uninstall or device loss. The existing portable export and independent-copy restrictions remain in force.

## Earlier design and initial proof

# Local recovery generations · test-only design

**Decision:** pursue a reversible local switch as a separate product option. No external file creation is required to avoid overwriting the current tracker. This can address replacement risk while the installation and its private storage remain intact. It does not meet the independent portable safety-file requirement. No live switch, restore, pruning or schema change is authorized. Keep replacement disabled and retain [the review gates](RESTORE_REVIEW.md), [safety image safeguards](SAFETY_COPY.md) and [shared destination decision](DOWNLOADS_SAFETY_DECISION.md). A change from requiring an external copy to accepting local undo needs explicit product approval and clear owner consent.

## Evidence and limits

[GenerationProofTest.kt](https://github.com/lfx3142000/habit-bead-portrait-app/blob/d03b3be98c2ccf9f66774f4c9311a84ca7286a53/app/src/androidTest/java/com/habitbeads/app/data/candidate/GenerationProofTest.kt) is under androidTest only. [Run 51899456308](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51899456308) at d03b3be passed assembly, JVM tests, lint, schema comparison and 43 connected API 33 tests including five new cases. [Temporary results](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51899456308/artifacts/17893257150). The separate PendingTapTest was excluded. No production launcher entry point exists for switching.

The fixture uses UUID-scoped, file-backed Room v2 databases, a separate SQLite catalog and synthetic preferences. It never opens the real tracker. The original and stage are immutable throughout the switch. A portable v1 byte stream is decoded once and normalized back through the codec to verify references, dates and order. Each generation is committed, closed, reopened, recaptured and compared with the expected full HBSF bytes. The catalog binds each slot to its verified digest. The sole atomic operation updates the selected slot and epoch by compare-and-set. No transaction across databases is assumed.

- Free to empty, intentional empty to five habits and archived-only simulated Pro to six habits passed. Fixtures include repeated counts, zero-count and hidden history, custom color, goal, timestamps, revision 72 and sequence 103 above the last ID 41. Restored empty generations stayed empty without seeding.
- Cancel, failure after staged row insertion, simulated budget rejection, denied free access, changed access, wrong review revision, modified stage, and exceptions after pointer update before commit failed closed. Undo was tested with both failure and success. An old epoch could not be reused after returning to the original.
- Reopening the catalog and generation handles verified the chosen identity and original logical image. Both generations survived undo. Only test teardown removed sandbox files. Preferences matched at completion. The access test deliberately toggled and restored a synthetic preference. No entitlement came from backup data.
- These are logical byte comparisons and SQLite rollback tests under one writer. No actual process kill, full disk, power cut, multi-process races, signed upgrade or physical device was tested. The budget parameter simulates refusal only. The harness has fixed slots, a Boolean confirmation and no normal editing. It is not a production storage implementation.

## Proposed owner flow

1. **Review backup** remains read-only. Show source time, current and incoming active habits, dates, bead and goal totals, range, theme, hidden and archived record counts, conflicts and estimated extra storage. Never infer full recovery from portable v1. It omits archives. Explicitly flag an empty selection.
2. Offer **Prepare a separate tracker** only after the gates below pass. Explain: “Your current tracker stays on this device. You can switch back later. Clearing app data, uninstalling, losing the phone or storage damage can remove both trackers. This is not a portable backup.” Do not write to the selected file or share anything. Allow cancellation at every step before commit.
3. After staging and verification, focus **Cancel**. Require a separate **Switch to reviewed tracker** action. For an empty target say “The selected tracker has no habits. Your current tracker will stay saved locally.” Never resume confirmation after restart. Invalidate on stale review, changed access or cancellation.
4. Show the active tracker and **Switch back** with both summaries and a Cancel-first confirmation. Preserve edits made since activation in another protected generation. Do not merge, silently discard or automatically prune either side. No delete feature in this scope. If space runs out, block new staging and keep the current tracker accessible.

## Production invariants still required

- Use a private no-backup storage boundary for the catalog and every generation including journals. Audit Android backup rules, downgrade behavior and direct database consumers. Adopt the existing database non-destructively without copying an open SQLite file or ignoring its WAL. Verify the full image, timestamps, ID high-water mark, initialized and legacy-import flags. Never reopen a generation through first-run seeding. Preserve unrelated preferences outside the catalog.
- Bind a random immutable generation ID, verified source and destination hashes, settings revision, catalog epoch and access context to one volatile confirmation. Recheck both access directions under the serialized writer. Reject custom colors or excess habits when recovery would be forbidden. Never grant premium. A later entitlement loss must not erase retained data. Define a safe read-only recovery policy before enabling this feature. A downgrade with no guaranteed path back is a blocker.
- Reserve space for both trackers, protected original, rollback workspace, catalog, WAL, temp files, verification and emergency headroom. Check validated byte and row limits, available capacity and write errors. Do not trust a multiplier alone. Reject unsupported schemas, unchecked identities, missing sequence state, corrupt catalogs or inability to ensure recovery. Never overwrite an existing file, even an abandoned stage.
- Freeze or serialize all writers, drain accepted operations and recheck the original revision and full digest just before activation. Use one exclusive owner and a process lock. Close old handles, invalidate drafts, queued commands, flows and ID-based callbacks. IDs are generation-local. Keep the protected original sealed. For future editing create a separate verified working copy, including on undo. Never edit a sealed image in place. The active working revision may advance independently. Avoid treating its old digest as valid after edits.
- Fully commit, checkpoint as necessary, close and verify file sets before any pointer can reference them. Prove filesystem and directory durability on supported devices. Use a durable catalog transaction for the active ID, recovery ID, seal metadata and a strictly increasing non-reused epoch. Verify expected active ID, epoch and revision. Never rewind the global change token. Reject counter exhaustion. Never rely on matching row IDs or just a per-file revision after switching.
- On startup read committed catalog state only. Before commit retain the original. After commit validate the selected generation and offer explicit rollback to the protected prior one. Ignore uncommitted stages without deleting them. On ambiguous or missing state stop in a recovery-only error screen. No automatic activation, rollback, mutation, defaults or deletion. Test real process death before and after staging, seal, catalog commit, first open, pending edits and undo. Require exactly one valid selection, intact prior data and no replay after every restart.
- Before shipping, test disk exhaustion and corruption, rapid edits during preview, duplicate confirmations, access changes, repeated switches, cancellation and actual launcher behavior on disposable devices. Require a separately authorized production integration, exact signed build 58 update verification and owner-facing physical QA. Keep external safety writes disabled unless independently proven.
