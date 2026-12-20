# Design

Line numbers cite the baseline `app/src/main/java/dev/konraditurbe/osmosis/camera/CameraSession.kt` at commit `e32f0a2` (2635 lines) unless a path says otherwise. See proposal.md for motivation and specs/camera-session-structure/spec.md for the behaviour contract.

## Context

`CameraSession` extends `DumlSession` (net/DumlSession.kt, 341 lines), which owns the transport (`protected val tx`, DumlSession.kt:29), `keepAliveOn` (:34), `playbackReported` (:41), `moreAvailable` (:64), the byte helpers `hex/le32/u32le` (:187-193, protected) and the per-frame status decoder `applyStatusFrame` (:225, shared with `DroneSession`). Everything camera-specific is in the one subclass.

What is in `CameraSession.kt` today, by concern and cost to extract:

| Concern | Baseline lines | Touches socket/session state? |
|---|---|---|
| List-frame readers and query builders | 267-276, 532-541, 677-686, 1567-1644, 1706-1830, 1908-1930 | No — pure functions of bytes |
| List-transfer state machine (`Answer`, `ListTransfer`) | 203-262 | No — pure, constants at 2572-2607 |
| Pagination rules | 143-147, 174-183, 723-753, 854-931 | No — pure, but read `pageSize` and `debugPageForce` (instance/companion) |
| Pagination bookkeeping and per-store split | 185, 279-287, 482-512, 618-645 (state part), 755-776 (`logPageEvidence`), 890, 1646-1704 | State only (HashMaps, cursors); logs |
| Manifest decoding | 1876-2505 | `log`, `dumpBudgetBytes` (45), `u32le` |
| Status scanning | 1332-1353 | No — calls `applyStatusFrame` per frame |
| Registration frames | 69-72, 100, 2509-2564 | No |
| Media commands (payloads, reply decode) | 837-852, 1459-1463, 1499-1504, inline reply decode at 1389 and 1519-1521 | No |
| List I/O flows | 325-381, 390-530, 553-645, 647-721 | Yes — sends, receives, tears the session down |
| Delete / favourite / highlight flows | 788-835, 1366-1457, 1465-1535, 1537-1565 | Yes |
| Playback hold | 119-122, 1021-1137 | Yes — keep-alive thread owns sends |
| Inline command queue | 933-1019, loop body 1201-1245 and 1289-1292 | Yes — enqueue/wait on the requesting thread, service/dispatch on the keep-alive thread |
| Lifecycle (registration, keep-alive, close, write refresh) | 297-323, 1139-1330 | Yes |

Constraints that shape the design:

- `sendDuml` bumps `cmdCounter`/`dumlSeq` with no lock (see the `enterPlaybackConfirmed` KDoc, 1018-1020). Only one thread may send at a time; the keep-alive thread owns sends while it runs. The split must not add a thread, a lock, or a hand-off.
- Five public operations are `@Synchronized` on the `CameraSession` instance (`fetchNextPage` 552, `expandBurstGroup` 646, `getHighlights` 787, `deleteFiles` 1365, `setFavorite` 1505) plus `refreshSessionForWrite` (1158); the lock comment at 1148-1157 explains why. Java monitors are reentrant, so `deleteFiles -> refreshSessionForWrite` nests. The monitor must stay the `CameraSession` instance.
- `moreAvailable` is a `@Volatile` property with `protected set` on `DumlSession` and is read by the UI thread.
- `MainActivity.kt` touches only the constructor (:1983) and the three companion debug flags (:817, :824, :828). Both stay.
- A Kotlin class cannot be split across files, and extension functions in other files cannot reach `protected` members of `DumlSession`. Extracted I/O therefore needs an explicit seam.
- No camera hardware and no socket test harness exists. `DumlTransport` is a final class that opens a real `DatagramSocket` (DumlTransport.kt:93-103).

## Goals / Non-Goals

**Goals:**
- `CameraSession.kt` falls from 2635 lines to at most ~700, containing only construction, registration, the keep-alive loop, teardown, the `MediaSession` entry points, the host adapter and the debug flags.
- Every extracted unit has one reason to change and a test that can run on the JVM.
- Code moves verbatim. Any edit inside a moved body is mechanical: a receiver (`host.sendDuml` for `sendDuml`), a parameter that replaces an instance read (`pageSize`), or a constant qualified by its new owner.
- Existing tests keep pinning the same behaviour after migrating to the new homes; none is weakened or deleted except the `*ForTest` forwarding seams.

**Non-Goals:**
- No behaviour, byte, order, timing or log-text change (log lines are what testers send; `tools/hexdump_to_bin.py` parses the manifest dump).
- No de-duplication of the "tear down keep-alive, open a fresh session, resume" preamble (`keepAliveOn = false; Thread.sleep(600); tx.close()`, then `if (tx.isOpen) runCatching { startKeepAlive() }`) repeated in `fetchNextPage` (sleep at 590), `expandBurstGroup` (667), `getHighlights` (809), `deleteFiles` (1408), `verifyDeleted` (1429) and `setFavorite` (1529). The six copies get one name (`SessionHost.dropLiveSession`/`resumeKeepAlive`) holding the identical statements, nothing smarter. `refreshSessionForWrite` (1172-1176) uses `runCatching { Thread.sleep(600) }`, differs, and keeps its own copy.
- No change to `DroneSession`, `MediaSession`, `MainActivity`, `DumlTransport` behaviour, or resources/strings.
- No rename of wire-level concepts, log prefixes or debug flag names. No new feature, even where the code invites one.

## Decisions

### D1. Three kinds of unit: pure objects, state holders, host-driven flows

1. **Pure** (no socket, no session state, no `log` unless it only formats): `ListWire`, `ListTransfer`/`Answer`, `Pagination`, `MediaCommands`, `SessionFrames`, `StatusFrames`. Kotlin `object`s or top-level classes with no constructor dependencies.
2. **Logging/stateful but socket-free**: `ManifestDecoder` (owns `dumpBudgetBytes`), `RecordReader`, `FlatManifestScrape`, `ListingState`. Constructed once per session with `log` and, for `ListingState`, `pageSize: () -> Int` and `forceWalk: () -> Boolean` lambdas that read the companion debug flags live.
3. **Host-driven flows**: `PlaybackMode`, `InlineCommandQueue`, `MediaListing`, `MediaOps`. They never see `DumlSession`; they get a `WireLink` or `SessionHost`.

Alternatives considered: (a) leave I/O in `CameraSession` and only extract 1-2 — rejected, the class would still be ~1700 lines and the sequence-sensitive code (the part that actually breaks on hardware) would stay untestable; (b) one `internal` super-interface — rejected, `PlaybackMode` needs six members, `MediaOps` fifteen, and a fake for the first should not have to stub the second.

### D2. Two narrow interfaces, one adapter, no new thread or lock

```kotlin
internal interface WireLink {
    val log: (String) -> Unit
    fun sendDuml(set: Int, cmd: Int, payload: ByteArray, receiverType: Int, receiverId: Int, cmdType: Int = 2)
    fun sendAck()
    fun recvAll(durationMs: Long): List<ByteArray>
    fun findReply(datagrams: List<ByteArray>, set: Int, cmd: Int): ByteArray?
    fun findRespStatus(d: ByteArray, set: Int, id: Int): Int?
    fun ingestStatus(datagrams: List<ByteArray>)      // was parseStatus
    val playbackReported: Boolean?
}

internal interface SessionHost : WireLink {
    val keepAliveOn: Boolean
    val peerIp: String?                                // tx.peerIp
    var moreAvailable: Boolean
    fun openAndRegister(ip: String, subscribe: Boolean): Boolean
    fun dropLiveSession()                              // keepAliveOn = false; Thread.sleep(600); tx.close()
    fun resumeKeepAlive()                              // if (tx.isOpen) runCatching { startKeepAlive() }
    fun refreshSessionForWrite(what: String): Boolean
    fun runCommand(set: Int, cmd: Int, payload: ByteArray, receiverType: Int, receiverId: Int,
                   cmdType: Int = 2, replySet: Int = set, replyCmd: Int = cmd, timeoutMs: Long = 2500): ByteArray?
    fun runManifestQuery(payload: ByteArray, vararg primeFrames: ByteArray, timeoutMs: Long = 4000,
                         sdTransfer: ListTransfer? = null, internalTransfer: ListTransfer? = null): ByteArray?
    fun fetchFileList(ip: String): List<CameraFile>
    fun reportProgress(percent: Int)                   // onFetchProgress?.invoke
}
```

`CameraSession` declares one `private val host = object : SessionHost { ... }` inside its body (so it may call the `protected` members of `DumlSession`) and passes it to the flows. It does not implement the interfaces itself: `DumlSession.log` is `protected val`, which clashes with a public interface property.

`@Synchronized` stays on the `CameraSession` overrides and on `refreshSessionForWrite`; extracted classes declare no `@Synchronized`, no `synchronized` block and no thread. Every flow runs on the caller's thread exactly as before (inside the instance monitor for the five synchronized entry points; `fetchFileList` is not synchronized today and stays that way). Threads are split by who sends, as the KDoc at 1018-1020 requires: `PlaybackMode` methods and `InlineCommandQueue.service`/`dispatchNext` run only on the keep-alive thread (or the session thread before it starts); `InlineCommandQueue.runCommand`/`runManifestQuery` (959-998) run on the REQUESTING thread, which only enqueues a `PendingCmd` onto the `ConcurrentLinkedQueue` and polls `done` with `Thread.sleep(30)` until the keep-alive tick completes it. They must never be called from the keep-alive thread, or the wait would block the very loop that completes it. `InlineCommandQueue` therefore documents two thread roles per member and adds no thread, lock or hand-off.

Alternative considered: make `DumlTransport` `open` and inject a scripted subclass through a new `DumlSession` constructor parameter, which would let tests drive the unmodified monolith. Rejected for this change: it widens the blast radius into `net/` (shared with `DroneSession`), needs a fake that reproduces `open`, `handshake`, `syncSeqToPeerChannel` and the socket lifecycle, and the host seam gives the same test power on the extracted units for far less. Recorded as the fallback in "Open Questions" if verbatim-move review (D4) is judged insufficient.

### D3. Where each symbol goes

New files, all in package `dev.konraditurbe.osmosis.camera`, all `internal` unless noted.

| New file | Kind | Moved symbols (baseline lines) |
|---|---|---|
| `ListWire.kt` — `object ListWire` | pure | `manifestBytes` (1586), `countMediaPaths` (1567), `readPathField` + `TlvField` (1908-1930), `hasEndMarker` (1706), `chunkTally` (1749), `chunkCensus` (1720), `controlFrames` (1814), `forEachListFrame` (1770), `answerState` (1792), `streamsEnded` (1738), `distinctPaths` (1824; takes `ByteArray`, callers pass `blob.toByteArray()` as today), `listCmd` (532; gains a `pageSize: Int` parameter replacing the instance getter), `SD_QUERY_CTR`/`INTERNAL_QUERY_CTR` (267-268), `SD_RELEASE`/`SD_PROCEED`/`listRelease`/`listProceed` (272-276), `groupCmd` (677) |
| `ListTransfer.kt` | pure | `Answer` (203), `ListTransfer` (227-262), companion tuning constants `STREAM_QUIET_TICKS`, `PROCEED_WAIT_*`, `*_SILENT_*` (2572-2591), and `ListTransfer.byBatch(ctr, hold)` / `byTick(ctr, hold)` replacing `transferByBatch`/`transferByTick` (436-448) |
| `Pagination.kt` — `object Pagination` | pure | `SD_STORE`/`INTERNAL_STORE`/`NEWEST_SD`/`NEWEST_INTERNAL` (143-147), `PAGE_SIZE` (156), `COUNT_MAX` (2607, companion), `SliceInfo` (174), `PageStep` (854), `storeOf` (870), `storeSlice` (875), `oldestHandle` (886), `pageKey` (893), `hasOlderPage` (723), `storeHasOlderPage` (738), `stepPagination` (909). `pageSize` and `debugPageForce` become explicit parameters (`hasOlderPage(pageSize, sliceSize, cursor)`, `storeHasOlderPage(pageSize, ...)`, `stepPagination(pageSize, forceWalk, ...)`). Note `hasOlderPage`'s existing first parameter is the *slice* size and `this.pageSize` the asked size; the move renames the former `sliceSize` to stop the shadowing and changes nothing else. |
| `ListingState.kt` — `class ListingState` | stateful, socket-free | `sdCursor`/`internalCursor`/`seenKeys` (285-287), `lastSlices` (185), `lastAnswers`/`storeEnded`/`unansweredPages` (279-281), `unansweredStores` (482), `noteEndedStores` (490), `holds` (498), `storeName` (618), `cursorLog` (890), `logPageEvidence` + `Quad` (755-776), `collectStores` (1646-1704) with its two `SliceInfo`/answer bookkeeping lines, and the state half of `takePage` (625-645) as `takePage(...)`; `fetchFileList`'s seeding block (356-368) as `seed(files)`, which returns the computed `moreAvailable` for the caller to publish |
| `ManifestDecoder.kt` — `class ManifestDecoder(log)` | logging, socket-free | `decodeManifest` (1890) as `decode(bytes, store = "")`, `decodeComposite` (1945) as `internal fun`, `withCmdHandles` (1999), `fitLabel` (1982), `storeTag` (1972), `listBoundary` (2060), `flagHandleCollisions` (1876), `dumpManifest` (2344), `dumpBudgetBytes` (45), `DUMP_MAX_BYTES` (48) |
| `RecordReader.kt` — `class RecordReader(log)` | logging, socket-free | `resolveRecord` (2072), `starFlag` (2269), `starFlagBySignature` (2303), `STAR_SIG` (2316), `fpsInRange` (2446), `nextHead` (2430), `resolutionForIndex` (2320; in the companion, still `internal`), `VIDEO_EXTS` (74; companion) |
| `FlatManifestScrape.kt` — `class FlatManifestScrape(log)` | logging, socket-free | `parseFlat` (2376), `fpsFor` (2418), `recordStart` (2472), `handleForName` (2486), `sizeForName` (2493), `indexOf` (2499), `primaryExts`/`proxyExts` (1827-1828) |
| `MediaCommands.kt` — `object MediaCommands` | pure | `deletePayload` (1459), `favoritePayload` (1499), `highlightCmd` (837), `parseHighlights` (842), and `replyStatus(reply)`: the identical `u16-LE-if-two-bytes-else-one-byte` expression at 1389 and 1519-1521 (delete's is `if (reply != null)`, favourite's `reply?.let`; the helper takes a non-null reply and each caller keeps its own null handling), named once |
| `SessionFrames.kt` — `object SessionFrames` | pure | `APP_PRESENCE` (100), `paramSubs` (69), `appDeviceInfo` (2509), `subscription` (2556), `setTimePayload(nowMs, tz)` (the byte assembly in `syncTime`, 2523-2547), `PLAYBACK_ENTER = hex("01010001")` and `PLAYBACK_LEAVE = hex("01010000")` (code sites 601, 691, 819, 1032, 1288, 1380, 1516, 1539 for enter and 1302 for leave; payload arrays are never mutated by `DumlTransport.sendDuml`, verified in task 2.5) |
| `StatusFrames.kt` — `object StatusFrames` | pure | the scan loop of `parseStatus` (1332-1353) as `inline fun forEachFrame(datagrams, visit: (set, id, payload) -> Unit)`, CRC8 check via `DjiCrc.computeCrc8` kept; `CameraSession.parseStatus` becomes `forEachFrame(d) { s, i, p -> applyStatusFrame(s, i, p) }; emitStatusIfChanged()` |
| `PlaybackMode.kt` — `class PlaybackMode(link: WireLink)` | host-driven | `playbackHeld`/`releasePlaybackOnExit`/`playbackReleased` (119-122) as `@Volatile var held/releaseOnExit/released`, `enterPlaybackConfirmed` (1021) as `enterConfirmed`, `enterPlaybackViaControl` (1082) as `enterViaControl`, the leave block at 1300-1308 as `leave()`, the 10 s re-assert at 1287-1288 as `reassert()` |
| `InlineCommandQueue.kt` — `class InlineCommandQueue(link, stepTransfer)` | host-driven | `PendingCmd` (933-949), `cmdQueue`/`awaitingCmd` (951-952), `runCommand` (959) and `runManifestQuery` (976) bodies, the per-tick servicing block 1201-1245 as `service(datagrams)`, and the dispatch at 1289-1292 as `dispatchNext()`. `stepTransfer` is a constructor lambda `(ListTransfer, Int, ByteArray, Int) -> Boolean` bound to `MediaListing.stepTransfer`. `runManifestQuery`'s `sdList: Boolean` becomes the two ready-made `ListTransfer?` arguments (built by `MediaListing` at the same moment as today, 982-988). |
| `MediaListing.kt` — `class MediaListing(host, decoder, state)` | host-driven | `fetchFileList` body (325-381) as `fetchNewest(ip)`, `queryNewestPage` (390), `collectPage` (411), `stepTransfer` (452), `retrySdIfNotReady` (514), `holdPlayback` (383), `fetchNextPage` body (553-597), `freshSessionPage` (599), `expandBurstGroup` body (647-675), `freshSessionExpand` (689), `GROUP_EXPAND_LIMIT` (284), `PAGE_STREAM_TIMEOUT_MS` (2600), `UNANSWERED_PAGE_LIMIT` (2594) |
| `MediaOps.kt` — `class MediaOps(host)` | host-driven | `getHighlights` body (788-815), `freshSessionHighlights` (817), `deleteFiles` body (1366-1424), `verifyDeleted` (1426), `freshSessionDelete` (1465), `delCounter`/`favCounter` (1481-1482), `setFavorite` body (1506-1535), `freshSessionFavorite` (1537) |
| `SessionHost.kt` | interfaces | `WireLink`, `SessionHost` from D2 |

Stays in `CameraSession.kt`: class declaration and KDoc (1-29), companion debug flags `debugNoWriteRefresh`/`debugPageForce`/`debugPageSize` (2618, 2626, 2633; unchanged public API), `openAndRegister` (297), `startKeepAlive` loop skeleton (1184-1310, minus the extracted blocks), `close` (1320), `refreshSessionForWrite` + `WRITE_WINDOW_MS` (1139-1182), `parseStatus` (3 lines), `syncTime` (send + log only), `onFetchProgress` plumbing, the `host` adapter, and one-line `@Synchronized` delegations for `fetchNextPage`, `expandBurstGroup`, `getHighlights`, `deleteFiles`, `setFavorite`; `fetchFileList` delegates to `MediaListing.fetchNewest`.

### D4. Verbatim moves, checked by diff, not by trust

Each move task is one commit-sized step whose review criterion is `git diff --color-moved=dimmed-zebra -w` showing the body as moved text, with only the mechanical edits listed in Goals. Moves of pure code are additionally covered by golden/characterization tests that exist before the move (see "Test inventory"). Moves of flow code are covered by scripted-host tests added in the same step, whose expected frame sequences are taken from the baseline source and KDoc (for example `collectPage`'s documented "SD release on batch 1, internal query on batch 2, internal release and the end of the page on batch 3", 402-410) — not from the moved code's own output.

### D5. `u32le` and the test seams

`u32le` is needed by `ManifestDecoder`, `RecordReader`, `FlatManifestScrape`, `ListWire` and `stepTransfer`. It moves to `DumlTransport.Companion` beside `le32`/`hex` (DumlTransport.kt:414-421); `DumlSession.u32le` (:191) becomes a pass-through like its neighbours, so `applyStatusFrame` and `DroneSession` are untouched. The six `*ForTest` seams at 1831-1856 are deleted; tests call the new units. `DumlSession.applyStatusFrameForTest` (DumlSession.kt:336) stays — it belongs to the shared decoder, not to this split.

### D6. Debug flags stay on `CameraSession`

`CameraSession.debugNoWriteRefresh`, `debugPageForce` and `debugPageSize` are set from `MainActivity` (817-828) and read on other threads. Moving them would force an edit in `MainActivity.kt`, colliding with `split-main-activity`. They stay `@Volatile` in the companion; `ListingState` reads them through lambdas at call time, so a flag flipped before a page is requested still applies.

## Test inventory

Existing tests that pin camera-session behaviour, what they pin, and how they migrate.

| Test file (`app/src/test/java/dev/konraditurbe/osmosis/`) | Pins | Uses | After |
|---|---|---|---|
| `camera/ManifestGoldenTest.kt` | every decoded field of all 16 captures against `manifests/golden/*.golden.txt` | `decodeManifestBlobForTest` | `ManifestTestSupport.decodeBlob(raw)` — no expectation changes |
| `camera/CompositeManifestTest.kt`, `Op3ManifestTest.kt`, `Op4ManifestTest.kt`, `Op3MixedCardTest.kt`, `PhotoHandleTest.kt` | CompositePack record fields, groups, star/handle rules | `decodeCompositeForTest`, `decodeManifestForTest` | `ManifestDecoder({}).decodeComposite(..)` / `.decode(..)` |
| `camera/DatalinkManifestTest.kt`, `HandleValidationTest.kt`, `ManifestFuzzTest.kt`, `ManifestInvariantTest.kt`, `NanoLoopVideoTest.kt`, `Oa4ManifestTest.kt`, `Oa4StarredManifestTest.kt`, `Oa6LiveCardTest.kt`, `Op3LiveCardTest.kt` | record count == header count, handle collisions, fuzz robustness, per-model layouts | `decodeManifestBlobForTest`, `decodeManifestForTest` | same helper / decoder calls |
| `camera/ManifestRobustnessTest.kt` | `4A 01` on another command is not a manifest; Xtra path-length is not a star; per-store split vs handle bit; unattributable blob stays unstamped; short page = end; end marker; stream completion | `decodeManifestBlobForTest`, `collectStoresForTest`, `endMarkerForTest`, `hasOlderPage`, `streamsEnded` | `ManifestTestSupport`, `ListingState.collectStores`, `ListWire.hasEndMarker(ListWire.manifestBytes(..))`, `Pagination.hasOlderPage`, `ListWire.streamsEnded` |
| `camera/PaginationTest.kt` | list request bytes (newest page equals the proven blob, cursor LE at 10-13, count stays 45), `storeOf`, per-store cursors, SD-only/internal-only paging, dedup, truncation | `buildListCmdForTest`, `storeOf`, `stepPagination`, `SliceInfo` | `ListWire.listCmd(ctr, cursor, pageSize = 45)`, `Pagination.*` with explicit `pageSize = 45, forceWalk = false` |
| `camera/SdListTransferTest.kt` | `answerState` over the raw captures and synthetic frames, `ListTransfer` release/proceed/silence rules, `SD_RELEASE`/`SD_PROCEED` equal `DroneManifest.listAck/transferGo` | `s.answerState`, `s.SD_RELEASE`, `s.listRelease`, `CameraSession.Answer/ListTransfer` | `ListWire.answerState`, `ListWire.SD_RELEASE`, top-level `Answer`/`ListTransfer` |
| `camera/FileOpPayloadTest.kt` | delete/favourite payloads byte-for-byte vs Mimo, counter advance | `deletePayload`, `favoritePayload` | `MediaCommands.*` |
| `camera/VideoFormatIndexTest.kt`, `core/VideoFormatsTest.kt` | video-format index to resolution table; `VideoFormats` fallbacks | `resolutionForIndex` | `RecordReader.resolutionForIndex` |
| `net/StorageStatusTest.kt` | shared `applyStatusFrame` (`0x02/0xDC`) | `CameraSession({}, 9004, true).applyStatusFrameForTest` | unchanged |
| `net/DumlTransportTest.kt` | framing | — | + one `u32le` assertion |
| `drone/DroneManifestTest.kt` | drone payloads equal the camera's with a documented delta | `DroneManifest.*` only (KDoc links `CameraSession.favoritePayload`/`deletePayload`) | KDoc links retargeted to `MediaCommands` |

Coverage gaps and the characterization tests that close them (all deterministic, JVM-only):

| Gap | New test | Expectation source |
|---|---|---|
| Per-store slice facts (`declared`, `records`, `endMarker`, `ended`, answer state) for raw captures are only spot-checked | `SliceInfoCharacterizationTest`: for `nano_45.bin`, `xtra_13.bin`, `oa6_sd_3.bin`, `oa6_internal_2.bin`, `op3_*`, `oa4_6.bin` run `collectStoresForTest` + `lastSlicesForTest`, assert literals | recorded on the unmodified tree in task 1.1 |
| Decode-time diagnostic log lines (`decoded N CompositePack records`, `2 manifest lists`, `handle fit`, `per-store lists`, `SD slice empty — reply frames by request counter`) unpinned | `DecodeLogCharacterizationTest`: collect `log`, compare with `manifests/golden-log/<fixture>.log.txt` | recorded on the unmodified tree in task 1.2 |
| `parseStatus` scanner (CRC8 gate, split frames, bare `0x55` in routing headers) unpinned | `StatusFramesTest` | synthetic frames built with `DjiCrc`; expectations from the comment at 1340-1343 |
| `groupCmd`, `highlightCmd`/`parseHighlights`, `subscription`, `appDeviceInfo`, set-time payload, playback enter/leave bytes unpinned | `MediaCommandsTest`, `SessionFramesTest` | hex literals copied from baseline source lines 677-686, 837-852, 2509-2564 and 2523-2547 |
| Flow frame sequences unpinned | `MediaListingTest`, `MediaOpsTest`, `PlaybackModeTest`, `InlineCommandQueueTest` on a scripted `SessionHost` | baseline KDoc/comments, see tasks 3.x |

`ManifestTestSupport` (new, test source) holds `decodeBlob(raw)` and the shared `ScriptedHost`.

## Dependencies

- **Must land first** among changes that edit `CameraSession.kt`, `net/DumlSession.kt` or `net/DumlTransport.kt`. Any later change touching list timing, pagination, delete/favourite/highlight flows, keep-alive or decoding must apply to the new file named in the D3 table; the integrator should rebase such branches onto this one rather than the other way round.
- **`MainActivity.kt`: no symbols touched.** Constructor call (:1983) and the three companion flags (:817, :824, :828) keep their names and types. This change therefore does not conflict with `split-main-activity`, and the two can land in either order.
- **Files this change touches outside `camera/`:** `net/DumlTransport.kt` (`u32le` added to the companion), `net/DumlSession.kt` (`u32le` delegates; KDoc at :50 and :147 retargeted), `core/CameraFile.kt` (KDoc at :62, :106), `drone/DroneManifest.kt` (KDoc at :204, :217), `docs/01-protocol-map.md` (links at :288, :312), `tools/hexdump_to_bin.py` (comment at :10), `core/VideoFormatsTest.kt`.
- Other changes in this batch: `clarify-download-failures` and `improve-action6-import-feedback` work in `net/` importer code and do not touch `CameraSession.kt`; `explain-remote-unavailable-controls` is dashboard/remote UI. [INFERENCE from their names; verify before ordering.]

## Risks / Trade-offs

- **A verbatim move silently changes a sequence or timing** → every I/O move is gated by the scripted-host sequence tests and the colour-moved diff review (D4); the manual device checklist in tasks.md covers what a fake cannot (real playback, real window drift).
- **`SessionFrames.PLAYBACK_ENTER` shared `ByteArray` gets mutated downstream** → task 2.5 verifies `DumlTransport.sendDuml`/`sendDumlRaw` only read the payload; constants are documented as immutable. If that check fails, expose them as functions returning a fresh `hex(..)`.
- **Moving `runManifestQuery`'s `sdList` flag to explicit transfers reorders object construction** → transfers are built by the caller immediately before `runManifestQuery`, the same statement order as 982-988; no other code runs between.
- **`holds(store)` is evaluated at query-build time** (it reads cursors and `storeEnded`) → `MediaListing` calls `state.holds(..)` while building the transfers, exactly when `runManifestQuery` did, before `cmdQueue.add`.
- **`@Synchronized` is lost on a moved flow** → no flow is reachable except through the five synchronized `CameraSession` entry points (`MediaListing.fetchNewest` is reached only from `fetchFileList`, which is not synchronized today either — preserved; `verifyDeleted` reaches it from inside `deleteFiles`' monitor). A grep for the `@Synchronized` annotation across `camera/` in task 3.5 confirms exactly six, all in `CameraSession.kt`.
- **Test migration noise hides a weakened assertion** → migration edits change only the call target and add `pageSize = 45, forceWalk = false`; expectations are untouched, reviewed with `git diff -w` per file.
- **Fifteen new files raise navigation cost** → mitigated by the D3 table, which becomes the first thing in the new `CameraSession` KDoc ("Where things live").
- **`ListingState.collectStores` needs `ManifestDecoder` and `ListWire` and `log`** → constructor injection only; no back-reference to the session.
- **Seed publishes `moreAvailable` once** → `fetchFileList` writes `moreAvailable` twice when `debugPageForce` is on (computed value at 363-364, then the forced one at 365). `ListingState.seed` returns the final value and `MediaListing` writes it once. Debug-flag-only, the settled value is identical, and the UI thread cannot observe a difference beyond a nanosecond-wide intermediate. This is the only deliberate deviation from a pure move.

## Open Questions

- Should `MediaListing` and `MediaOps` be `internal` or public? Assumed `internal`: nothing outside the package uses them; the public surface stays `CameraSession`.
- Should the delete/favourite request counters (`delCounter`, `favCounter`, 1481-1482) reset on a fresh session? Today they do not and live as long as the `CameraSession` instance; preserved as-is.
- If reviewers distrust the scripted-host tests as stand-ins for the pre-move monolith, the fallback is D2's rejected alternative (inject a scripted `DumlTransport`). It can be added as a first task without altering the rest.
