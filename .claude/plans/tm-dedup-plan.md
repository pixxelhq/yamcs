# M2: TM de-duplication before processing

**Status: built and tested 2026-12-07 on `feat/link-management`.** D1–D3 below taken as recommended.

## Contents
_Companion plan: [link-management-engineering-plan.md](link-management-engineering-plan.md) (§3 M2, §5.2 E6). Keep this list in sync when headings change._

- [Requirement](#requirement)
- [Today](#today)
- [Design](#design)
  - [Where](#where)
  - [Key (E6)](#key-e6)
  - [Window](#window)
  - [Config](#config)
  - [Counts (R7.3.3)](#counts-r733)
  - [Threading](#threading)
- [Out of scope](#out-of-scope)
- [Steps](#steps)
- [Tests](#tests)
- [Decisions to confirm](#decisions-to-confirm)

## Requirement
- **R7.3.1** (MCS-DEC-008): the same TM packet may arrive over more than one path. Only one copy updates parameters, alarms, command verification and the archive.
- **R7.3.3**: count TM frames on each path, including duplicates; the layer shows the counts; the first copy to arrive wins.

Source: the mission's link-management PRD and decisions register (separate mission repo, `MCS/`), re-read 2026-12-07.

## Today
Checked on `feat/link-management` @ `ca400c13b`.

1. Every link-delivered TM packet passes one method: `LinkManager.processTmPacket` (`yamcs-core/.../management/LinkManager.java:270`). It builds a `TM` tuple and calls `stream.emitTuple`. Frame-link VC handlers (`VcTmPacketHandler`) are `TmPacketDataLink` sublinks, so they go through it too.
2. Downstream of the stream: `StreamTmPacketProvider.StreamReader.onTuple` feeds the processor (parameters, alarms, verifiers) with no duplicate check; `XtceTmRecorder` stores with key `(gentime, seqNum[, pname])`, so the archive alone keeps one row.
3. Result: two antennas on one satellite double-trigger parameters, alarms and command verifiers. Packet websockets and any other stream subscriber also see both copies.

## Design

### Where
In `LinkManager.processTmPacket`, after the invalid-packet handling and before `emitTuple`. One check covers every subscriber of the stream: processor, archive, websockets. Replay (`ArchiveTmPacketProvider`) does not pass here and is unaffected.

New class `org.yamcs.tctm.TmDeduplicator`, one instance per TM stream that has de-dup on. `LinkManager` holds `Map<Stream, TmDeduplicator>` and looks it up in the sink lambda.

### Key (E6)
Recommended: a **128-bit hash of the full packet bytes** (Guava `Hashing.murmur3_128`, already on the `yamcs-core` classpath).

| Key | Stored TM (old gentime) | Packets without a time field (APID 0 time packet) | Depends on preprocessor |
|---|---|---|---|
| **Packet-bytes hash** (recommended) | Works: bytes are identical | Works | No |
| `(APID, seq count, gentime)` | Works | Fails: gentime falls back to reception time, which differs per path | Yes |

Two different packets with identical bytes need the same APID, seq count (14-bit, wraps per APID) **and** the same time field inside the window: not possible for timed packets, and for a 1 Hz untimed APID the wrap is 4.5 h, far past the window.

### Window
Entries expire by **arrival time** (`tmPacket.getReceptionTime()`), not gentime, so stored-TM dumps with old gentimes are handled the same as realtime. Configurable; default **60 s**. It must exceed the worst arrival-time difference between providers for the same packet. A cap on entries (default 500 000, about 30 MB) evicts the oldest first and logs a warning once per eviction burst, so a flood cannot grow memory without bound.

### Config
Opt-in per TM stream in `streamConfig`, default off so upstream behaviour and existing examples are unchanged (same approach as `tcActiveGate`):

```yaml
streamConfig:
  tm:
    - name: tm_realtime
      deduplicate: true
      deduplicateWindow: 60      # seconds of arrival time
      deduplicateMaxEntries: 500000
```

Parsed in `StreamConfig` into `TmStreamConfigEntry`.

### Counts (R7.3.3)
1. **Frames per path, including duplicates:** already counted before the sink (`dataInCount`; M11 extends it to every provider link). Nothing to change in M2.
2. **Duplicate packets dropped per path:** new. `LinkManager` keeps a counter per link, bumped when that link's copy is dropped. Exposed as `LinkInfo.duplicateCount` (new `int64` field in `links.proto`) in `ListLinks`, `GetLink` and the `links` websocket, so the layer reads it with the rest of the snapshot. A frame link's virtual-channel sublinks (`…vc0`) are the ones that write packets, so an aggregated link reports the sum over its sublinks: the station link's row gives the duplicates of the whole path. Found in the simulator e2e, 2026-12-07.
3. The `link` column of the emitted tuple names the path whose copy won, so the archive shows which antenna delivered each packet.

### Threading
Links call the sink from their own threads. `TmDeduplicator.isDuplicate(...)` does check-and-insert under one lock (a `LinkedHashMap` in insertion order, expiring from the head). The first thread to insert wins; `emitTuple` runs outside the lock. Cost per packet: one hash over at most 256 bytes plus one map operation.

## Out of scope
1. **Re-dump on a later pass** (same stored packet dumped again hours later): past the window, so the processor sees it again; the archive still keeps one row. Same as today.
2. **Copies on different streams** (e.g. a packet on `tm_realtime` and again on `tm_dump`): de-dup is per stream.
3. Frame counters on every provider link: M11.

## Steps
About half a day of code plus half a day of tests.

1. `TmDeduplicator` (+ unit test): hash, window expiry, entry cap, counters.
2. `StreamConfig`: parse the three keys into `TmStreamConfigEntry`.
3. `LinkManager`: build a deduplicator per enabled stream, check in `processTmPacket`, keep per-link duplicate counts.
4. `links.proto`: `LinkInfo.duplicateCount`; fill it in `LinkManager.registerLink` and `LinksApi.toLink`.
5. Docs: `docs/server-manual/` stream-config page (new keys) and links page (`duplicateCount`). Web UI: a "Duplicates" column on the link list, if it fits the existing table.
6. Update the engineering plan: §3 M2 row to "built", §5.2 E6 to decided, §7 verification step 2.

## Tests
1. **Unit** (`TmDeduplicatorTest`): same bytes inside the window dropped; after the window passed; different bytes passed; cap evicts oldest; two threads inserting the same packet admit exactly one.
2. **Integration** (`tests/.../TmDeduplicationIntegrationTest`, modelled on `TcActiveGateIntegrationTest`): two TM links on one stream with de-dup on. Send the same packet on both. Assert one parameter update in the realtime processor, one archive row, `duplicateCount` = 1 on the second link, 0 on the first. Repeat with a packet whose gentime is days old (stored-TM case). Repeat with de-dup off: two updates (guards the default).
3. **Simulator e2e** (`examples/pus-frames/tests/test-two-stations.py`, instance `pus-frames-2gs`): the simulator sends every TM frame to two station ports (`frame.tmExtraPorts`) and accepts TC on two (`frame.tcExtraPorts`, one on-board receiver). Checks: each packet seen once on the packet subscription, both stations' `duplicateCount` growing, TM still flowing with station A disabled; plus the M1 gate (no active link fails with the reason, `:activateTc` on A then on B moves the uplink, the other link sends nothing, both commands complete on board). Simulator unit tests in `PusFrameLinkTest`.
4. Existing suites: `mvn test -pl yamcs-core,tests` and the `examples/pus-frames` e2e scripts.

Results 2026-12-07: `TmDeduplicatorTest` 8/8; `TmDeduplicationIntegrationTest` 4/4 (3 of 4 fail with `deduplicate: false`, so it guards the feature); `yamcs-core` 1292 pass; `tests` 190/192, the 2 errors not from M2 (`PusIntegrationTest`: stale untracked `tests/yamcs-data/`, passes on fresh data; `PacketsReceptionIntegrationTest`: fails on clean `HEAD` too); `test-two-stations.py` 22/22 (123 packets, 123 copies dropped); `test-pus11.py`, `test-pus11-embedded.py`, `test-pus19-embedded.py` exit 0.

## Decisions to confirm
| # | Question | Recommendation |
|---|---|---|
| D1 | Key: packet-bytes hash or `(APID, seq count, gentime)`? | Packet-bytes hash (§Key). |
| D2 | Default window | 60 s; confirm the worst provider latency gap with operators. |
| D3 | Opt-in per stream, default off | Yes; mission config turns it on for `tm_realtime` (and `tm_dump` if dumps can arrive over two antennas). |
