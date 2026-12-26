# First adoption, capacity and scale · isolated milestone 8

The launcher has no live adoption command. These tests use the app's actual TrackerOwner queue and CandidateRepository handoff, then RecoveryOwner, against isolated synthetic contexts. The bootstrap database remains Room v2. No owner data, external files, purchase flow, main merge or APK distribution.

[Candidate bdde2b4](https://github.com/lfx3142000/habit-bead-portrait-app/commit/bdde2b42e9cd0299b7c3143f0fd3ade999a48907) passed [run 51930019022](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51930019022) with assembly, JVM tests, lint, Room schema checks and 64 connected API 33 tests. The host separately verified nine terminations with 18 independent reopens, three SQLite capacity failures with six independent reopens and one large-history run with fresh-process verification. [Permanent selected log](adoption-reliability.log) · [Temporary evidence 17905232559](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51930019022/artifacts/17905232559).

## How the evidence was collected

The [first run](https://github.com/lfx3142000/habit-bead-portrait-app/actions/runs/51928753118) at [35f015d](https://github.com/lfx3142000/habit-bead-portrait-app/commit/35f015d00cf09d66b4867ddd24dc55503324fc05) **failed overall**. Its ordinary-build scale case and nine interruption cases passed. The capacity harness failed to prove SQLITE_FULL, so none of its storage failures count. The revised harness compares canonical fixture paths, sets and checks max_page_count directly in the actual transaction and reports the underlying exception if the expected evidence is absent.

The host installs the ordinary debug + test APKs for timing on a disposable API 33 x86_64 emulator. The benchmark and inspection must use distinct PIDs. For fault injection it installs a second build from a temporary git archive. Scripted barriers and SQLite limits are absent from the ordinary APK. Each process barrier reports a PID, the host confirms it matches the running app, force-stops it, checks disappearance and runs two independent inspections. The ordinary connected suite excludes PendingTapTest. The host-only probe methods are idle there.

## First adoption

The 3,000-entry fixture includes duplicate names, explicit display order, notes, distinct goals, archive history, a zero entry and an ID sequence of 105. It seals revisions 19 and 20 around a queued bead edit, then adopts revision 20. Every restart compares the complete original HBSF against an independent recapture from the retained Room file, both earlier seal images and catalog, the bootstrap identity bytes and the legacy preference XML. None of these checks relies on the selection alone.

| Interruption | Required result on both inspections |
| --- | --- |
| Before creating marker | Original legacy owner allowed. Managed open fails. |
| Synced marker, synced directory, schema creation | Both owners refuse. No missing selection file created. |
| First image chunk or validated transaction before commit | Both owners refuse. No committed head, generations or chunks. |
| After transaction close before directory sync, after readback, during first managed open | Only managed epoch 1 opens. Exact UUID, chunk bytes, revision and original history. |

A blocked state is a safe stop, not a working self-repair feature. The owner still needs explicit recovery guidance and a separately verified repair protocol. Process death cannot establish device power-loss durability.

## SQLite capacity

The temporary archive limits page growth on a single synthetic selection database within the transaction. The harness requires an actual Android SQLiteFullException and verifies the ceiling. No shared disk was filled. Each case was inspected immediately and then in two fresh processes.

| Attempt | Limit at 4,096 bytes/page | Verified result |
| --- | ---: | --- |
| Initial authority write | 36,864 bytes | Blocked, no committed selection. Room and both seals preserved. |
| Switch back to a larger image | 118,784 bytes | Prior epoch 2 selected, both generations unchanged. |
| Edit followed by deliberately forced growth inside its transaction | 118,784 bytes | Epoch 2 retained its exact pre-edit bytes and identity. |

The edit probe requests a 1 MiB SQLite blob after updating the head because a same-size bead change can reuse pages. The failed operations did not return success. Switch and edit retired their session. This proves SQLite transaction failure handling under controlled page limits. It does not exercise failure of the filesystem, directory sync, WAL or preference writes.

## Scale method

The original contains 20,000 entries and its full image spans nine 64 KiB chunks. The test logs one bead on this tracker, imports another 20,000-entry tracker, switches back and returns, then submits six increments concurrently against one date followed by a decrement. Each accepted mutation increments revision once. The verifier reconstructs the expected full image allowing only the intended count, modified entry timestamp and revision to change. A separate SQLite reader compares every retained part and UUID with the expected ordered generations. Inspection in a fresh process reopens generation 4, verifies all four images, checks the original and both earlier seals and reenacts access loss and return with a synthetic preference. A retained Pro-only image blocks free access even when the latest generation fits the free limits. No data is erased.

Timing uses elapsedRealtime around managed service calls. Memory is process-wide Linux VmHWM from /proc/self/status, including Android and instrumentation overhead, reported separately per process. This is a single debug-emulator observation per revision with different runners. It does not measure rendered frames, a physical phone, release performance or isolated heap allocation.

## Measured results

| Operation | 35f015d baseline | bdde2b4 revised |
| --- | ---: | ---: |
| Adoption | 3,150 ms | 1,600 ms |
| First managed open | 1,403 ms | 851 ms |
| Warm read, one generation | 274 ms | 5 ms |
| Single bead, one generation | 1,826 ms | 1,178 ms |
| Stage portable history | 3,946 ms | 7,420 ms |
| Selection commit | 938 ms | 329 ms |
| Undo including preparation | 4,357 ms | 5,689 ms |
| Redo including preparation | 5,644 ms | 3,785 ms |
| Warm read, four generations | 725 ms | 27 ms |
| Six queued increments | 20,793 ms | 12,122 ms |
| One decrement, four generations | 3,400 ms | 2,154 ms |
| Four-generation cold reopen | 1,876 ms | 4,073 ms |
| Measurement process peak RSS | 337,776 KiB | 339,692 KiB |
| Inspection process peak RSS | 510,432 KiB | 270,436 KiB |

The original image measured 560,226 bytes. The final authority was 2,293,760 bytes. Revised burst completions occurred at 3,133 / 4,910 / 7,680 / 9,044 / 10,370 / 12,122 ms. All six plus the decrement survived reopen with the expected count 6 and revision 8. The run observed faster warm reads and burst completion but slower staging, undo and cold reopen. The first tap alone took over three seconds in this burst. This is unsuitable for interactive logging.

The only production-source change is a leased, in-memory validation result in ActivationLedger. It holds at most 32 proofs with no row or image data. Every read still fetches and hashes every byte. A prior decode can supply the revision only if generation UUID, epoch, SHA-256 and access match. A new owner starts empty. The head and chain checks, SQLite integrity checks, transfer, transaction and committed readback remain in place. The warm-ledger test mutates a returned byte array, changes access and corrupts stored bytes without closing. It verifies access and corruption cannot be hidden by a previous successful read.

## Why the launcher stays disconnected

The candidate still reads all retained chunks, checks SQLite integrity, rebuilds a disposable Room database on each edit, recaptures and re-encodes the working tracker and rewrites its full image. Timing the paths separately shows the cost of repeated validation. This benchmark cannot attribute all remaining latency to any single operation.

A safer incremental design to prototype separately is to keep immutable base images with an ordered per-generation change log in the same SQLite authority. Each accepted bead command would bind its generation UUID, epoch, expected revision, previous chain digest, local row ID, date, before/after count and timestamp. Under the existing owner queue, a single transaction must validate the live head, append one uniquely keyed revision and advance the head digest. Do not acknowledge or publish before durable commit and readback. On failure discard any speculative state and reload the last committed head. Rebuild a private Room working view from the base plus contiguous committed changes on open. Reject gaps, duplicates, wrong previous state, invalid access and digest mismatch. Validate full recapture before switching. Preserve the sealed source and all edited generations. Never auto-prune. Bound growth and block before exhaustion. This needs explicit schema/version handling, differential tests against repository semantics and repeated kill, capacity, corruption and performance gates before use. No such log is implemented here.

Outstanding gates include a usable access-loss policy, partial adoption recovery, true filesystem exhaustion and power loss, maximum-size histories and generation limits, sustained load, all managed commands and observer/picker integration, cancel-first confirmation, an exact signed build 58 upgrade and physical Android QA. Local generations remain separate from portable export and do not survive uninstall reliably.
