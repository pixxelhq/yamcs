# Link management: engineering plan from the PRD

## Contents
_Companion plans: [link-management-redesign-feasibility.md](link-management-redesign-feasibility.md) (options, counters, ICD inputs) and [link-management-analysis.md](link-management-analysis.md) (as-is audit). Keep this list in sync when headings change._

- [Context](#context)
- [1. What the PRD changes in the current plans](#1-what-the-prd-changes-in-the-current-plans)
- [2. Architecture under the controller model](#2-architecture-under-the-controller-model)
  - [2.1 Who owns what](#21-who-owns-what)
  - [2.2 Per-satellite control loop](#22-per-satellite-control-loop)
  - [2.3 Path state machine](#23-path-state-machine)
  - [2.4 Layer to MCS interface](#24-layer-to-mcs-interface)
  - [2.5 Link kinds per mission](#25-link-kinds-per-mission)
- [3. MCS (Yamcs) work items](#3-mcs-yamcs-work-items)
- [4. Layer work items](#4-layer-work-items)
- [5. Gaps the PRD leaves open](#5-gaps-the-prd-leaves-open)
  - [5.1 Questions for the PM](#51-questions-for-the-pm)
  - [5.2 Engineering decisions to make](#52-engineering-decisions-to-make)
  - [5.3 Proposed answers for Appendix A](#53-proposed-answers-for-appendix-a)
- [6. Register changes for the feasibility plan](#6-register-changes-for-the-feasibility-plan)
- [7. Verification](#7-verification)

## Context
Source: the mission's link-management PRD (MCS-PRD-001 v0.1, draft; front matter says 2026-11-30, last changed 2026-12-01 with scenarios 9–13) and the MCS decisions register (MCS-DEC-001 to MCS-DEC-042, v0.40, 2026-12-01), both in the separate mission repo under `MCS/`. Re-read them before relying on this summary; they change often.

**Update 2026-12-01 (MCS-DEC-036 to MCS-DEC-041):** station changes become reviewed requests in the layer, which writes the config (R7.2.13–R7.2.18); MOS pulls status, nothing is pushed to it (R7.6.14); theme 7.7 gets requirements and drops TM/TC tagging (R7.7.1–R7.7.4); a fleet view (R7.6.16–R7.6.20); and a fallback through the MCS while the layer is down, with recovery from the MCS state (R7.3.8–R7.3.11, R7.8.3, R7.8.7). Effects: last five rows of §1, M1/M9/M10, L1/L3/L6/L8/L10/L11, P1/P2/P5/P6/P8/P10/P11, E4/E7–E10.

**Update 2026-12-01 (MCS-DEC-042):** the layer alerts when a TM path's link is connected after AOS but the MCS has received no frames, or accepted no valid frames, on it for a configurable time; the MCS gives both counts per TM link (R7.3.12). Effects: last row of §1, M11, L3, P11, P12.

The PRD is the spec. This plan turns it into engineering work for the yamcs fork (`pixxel/master`) and the new layer, and lists what the PRD does not yet answer. Code facts below were checked on `feat/link-management` @ `78fa04192` (contains `pixxel/master` @ `afa925d22`).

## 1. What the PRD changes in the current plans
| Current plan says | PRD / decision says | Effect |
|---|---|---|
| Option A gateway (or Option D, one RTD-API link per kind) carries the data (feasibility §3, D1) | **Controller model** (MCS-DEC-027): the MCS keeps one link per station and kind; the layer only switches links through the MCS link API and carries no TM/TC | D1 is answered. Option A, §5 gateway design, Q2 and Q3 are dropped. Closest to Option B **without** `addLink`/`removeLink`: a station add is config + MCS restart in a pass gap (MCS-DEC-035, SOP in V1). |
| Provider envelopes and coding move to the gateway (feasibility §4 point 1) | Stay in the MCS (MCS-DEC-024, MCS-DEC-027) | All provider code (KSAT T501, LeafSpace JSON, ISTRAC STC block, TC session) is Yamcs link code on master. |
| Controller = Pass Mgmt module inside ESW (Q4) | The layer is the controller. Pass Mgmt is only its **pass source** ("MPS", MCS-DEC-004). The layer ships with the MCS alone and never depends on MOS (R7.2.2, R7.2.3) | Q4 reopens as "where the layer runs" (§5.2 E1). Pass Mgmt still has to exist and expose passes (PM-16). |
| Overlap: first pass to start keeps TC until its LOS (analysis §6.3, §6.7) | Same during the overlap, plus: operator may move TC in one action; at A's LOS TC moves to the in-progress pass, else to the next pass at its AOS (MCS-DEC-013, MCS-DEC-029, R7.4.11) | Reconciler TC rule rewritten (§2.2). |
| Margins `aos-60` / `los+30` for every link | Separate configurable leads: check start + interval, TM connect, TC connect, disconnect lag. TC becomes **active no earlier than AOS** (R7.1.2, R7.1.4, R7.1.5, R7.3.2) | Two TC states: connected and active. MCS change built 2026-12-07 (§3 M1, `tcActiveGate`). |
| Failed actions alert | Retry every path until that antenna's LOS: N tries at interval 1, then interval 2 (MCS-DEC-028, MCS-DEC-033). A failed check never blocks the connect (R7.3.4) | Retry policy is part of the reconciler, not a one-shot. |
| Secondary TC: manual failover only | Same, plus: allowed any time, sticky until an operator switches back, the old MCS is stopped and confirmed first, no fallback to the old MCS (R7.4.6, R7.4.7, R7.5.3, R7.5.4) | Commanding MCS is persisted layer state. |
| Not covered | Per-satellite fault isolation and freeze-then-recover (R7.3.7, R7.8.1); hung-MCS detection (R7.3.6); RBAC per mission/satellite (R7.8.4, R7.8.5); secrets store (R7.8.6); dry-run (theme 7.9) | New layer work (§4). |
| Not covered | Same TM packet over two paths updates parameters, alarms, verifiers and archive once; first copy wins (R7.3.1, R7.3.3) | New MCS work (§3 M2). Built 2026-12-07 (`deduplicate` TM stream option). |
| Station add = config + MCS restart in a gap, done by hand (SOP) | Additions, removals and changes are **requests in the layer**: a form per provider, a removal view, uplink and downlink enabled separately per station. A GSS engineer approves or rejects; the raiser or a GSS engineer can revoke before review. On approval the system writes every config file; the engineer then does a listed set of actions, including the MCS restart (MCS-DEC-036, R7.2.13–R7.2.18) | New layer work L10. MCS link blocks must be generated from templates, never hand-edited: the user fills a layer frontend page and the layer writes the MCS config (E7). The restart stays (MCS-DEC-035). |
| Link and station status published to the MCS and MOS | MOS is sent nothing; it reads TC path status from the layer API before a bit-rate change. Push or pull to the MCS is a design call. Link characteristics (Eb/N0, bit rate) in V2 (MCS-DEC-037, R7.6.14, R7.6.15) | L6 gets a read endpoint for MOS. E8 decides push vs pull. |
| Layer tags TM/TC with pass id (theme 7.7; E4) | Theme 7.7 covers only the layer's own link-action log. Append-only, tamper-detectable, configurable retention (MCS-DEC-038, R7.7.1–R7.7.4) | E4 dropped. L8 now has numbered requirements; method is E9. |
| View per satellite | Fleet view: one mission per screen, problems first (critical, warning, in pass, idle), sort by any column, timeline with satellite pick, time range and zoom, alert filter by satellite (MCS-DEC-039, R7.6.16–R7.6.20) | L6 additions; L1 must answer pass queries over a time range. Severity levels undefined (P11). |
| Only the layer controls links; operators get `ReadLinks` only (M9) | In normal operation only the layer; while the layer is down, an operator whose MCS role allows it turns links on/off and marks TC active **directly in the MCS** (SOP, not enforced). Each MCS alerts when the layer stops. After a restart the layer takes the MCS link state as truth; a TC link marked active meanwhile is a manual TC switch. Standby layer is priority S (MCS-DEC-040, MCS-DEC-041, R7.3.8–R7.3.11, R7.8.3, R7.8.7) | M9 reversed. M1 includes the UI action and audit (built 2026-12-07). New M10 (layer-down alert in the MCS). L3 restart rule rewritten (§2.2). P2 answered. |
| "Connected" (link status OK) taken as a working TM path | A TM link can be connected with no telemetry arriving (KSAT fault reported by operators). The layer alerts when a connected TM path gets no frames or no valid frames after AOS for a configurable time. Valid frames whose packets never reach processing are not caught (MCS-DEC-042, R7.3.12) | New M11 (frame counts on every TM link). L3 gets a no-frames watch. Severity in P11; whether to also cycle the link is P12. |
| One link per station and kind, kinds listed as TM, TC, CFDP, monitoring (feasibility §3, §5.1; MCS-DEC-027 lists the same four) | The kind set is per mission: TM and TC always exist; CFDP, monitoring and any other kind may or may not (user, 2026-12-07). A kind is a separate link only where the provider gives it its own connection (MCS-DEC-007: KSAT CFDP rides the TC link) | New §2.5 kind catalog. Only TM and TC are named in code; every other kind is config. Touches §2.2, §2.3, M1, M4, M7, L2, L10, E7, E8. |

## 2. Architecture under the controller model

### 2.1 Who owns what
| Component | Owns | Does not own |
|---|---|---|
| **MCS** (yamcs fork + mission config) | Station links (one per station and kind; kinds per mission, §2.5), provider transports and data formats, TC session handshake, the "active TC" gate, TM de-duplication, command queues and CFDP (MCS-DEC-026), archive of TM and station monitoring, layer-down alert (R7.3.8), operator fallback link control and its audit (R7.8.7) | Deciding which link is on or active in normal operation |
| **Layer** (new service) | Pass intake from the MPS, desired-state computation, link on/off and active-TC calls, pre-AOS checks (orchestration), retries, overlap and LOS rules, manual actions, commanding-MCS state, MCS health watch, alerts, audit log, view API (incl. MOS reads), RBAC, station change requests and config writing (R7.2.13–R7.2.18) | TM/TC bytes, queues, provider credentials beyond references |
| **MPS** (Pass Mgmt for this mission; Pixxel MPS for others) | Booked passes: satellite, station, AOS, LOS, uplink booked, status | Links |
| **UI** (MCS tab or own UI, MCS-OQ-002) | Display only; every call goes through the layer API (R7.6.8) | State |

The layer must run **outside** the MCS JVM: it has to survive an MCS restart, drive both MCS instances, and detect a hung MCS (R7.3.6). It should have a standby instance (R7.3.11, priority S).

### 2.2 Per-satellite control loop
Level-triggered, one isolated worker per satellite (R7.8.1). Each tick:
1. Read passes for the satellite from the pass cache (refreshed from the MPS; new, moved and cancelled passes handled by pass id, R7.1.6 to R7.1.8).
2. Read actual state of every link of that satellite from the commanding MCS and the other MCS (link list read live, R7.2.5).
3. Compute desired state per path at `now`:
   - TM path: on from `AOS - tmLead` to `LOS + offLag`, every booked antenna (R7.1.1).
   - TC path: connected from `AOS - tcLead` on the **commanding MCS** only, and only at stations with uplink enabled (R7.2.15); active per the TC rule below.
   - Other kinds (§2.5) follow the TM rule or the TC rule, per their `window` in the kind catalog.
   - Pre-AOS check: due from `AOS - checkLead`, every `checkInterval` until AOS (R7.3.2).
4. TC rule (one active path per satellite, R7.4.1):
   - Manual pick in force and its link still active → keep it (R7.5.6).
   - Else the active path stays where it is while its pass is in progress.
   - At its LOS → another in-progress pass with a connected TC path; else the next pass at its AOS (R7.4.11).
   - Never activate before AOS (R7.1.4). Every automatic move alerts in the layer and the MCS (R7.6.5).
5. Apply only the diff. A failed apply enters the retry policy (R7.3.5); it never blocks other paths.
6. Persist: manual overrides, commanding MCS, alert state, the last state the layer applied, and an audit record per action (R7.5.7, R7.6.6, R7.7.1).

On a per-satellite fault: stop applying for that satellite, leave links as they are (R7.3.7). On recovery: re-read, reconnect paths whose pass has not reached LOS, do not move TC back.

On a layer restart (R7.3.9, R7.3.10):
1. Read every link's on/off and active-TC state from both MCS. This is the truth; do not undo it.
2. Diff it against the persisted last-applied state. A difference is an operator's fallback action (R7.8.7). A TC link marked active meanwhile becomes a manual TC switch, kept until that antenna's LOS (R7.5.6).
3. Turn off links whose pass is past LOS.
4. Turn on at once the links of passes in progress or about to start. No pre-AOS check for a pass already past AOS. Alert on each late turn-on.
5. Resume the normal loop. Conflicting states (TC active on the other MCS, or on two links) are P10.

### 2.3 Path state machine
States from R7.6.9: `planned → pre-pass → (check failing | check failing · retrying) → connecting → (link failed | ready for AOS) → pass ongoing → post-pass`. "Ready for AOS" needs every link of the pass whose kind has `readyForAos` set (§2.5) connected: TM always, and TC where uplink is booked. The layer derives the state; the MCS supplies link status, session state and counters.

### 2.4 Layer to MCS interface
**Lean (E11):** the existing Yamcs API through the `yamcs-client` Java library: WebSocket with protobuf framing for streams, HTTP for calls. No new protocol on either side. One connection set per MCS instance; the same path works on localhost and to the other centre's MCS. Code facts checked on `feat/link-management` @ `78fa04192`.

| Direction | Mechanism | Notes |
|---|---|---|
| MCS → layer: link state and counters | `SubscribeLinks` (WebSocket) | Sends a snapshot of every link (status, `dataInCount`, `extra`) once a second, not on change (`LinksApi.java:66-72`). Feeds §2.2 step 2 and the R7.3.12 no-frames watch (M11). |
| MCS → layer: MCS alarms and events | `SubscribeAlarms`, `SubscribeEvents` (WebSocket) | Only if the layer must react to MCS-side alarms (e.g. session state, M5). |
| Layer → MCS: link control | `EnableLink`, `DisableLink`, `RunAction` (HTTP) | Already audited with the calling user (`links.proto` `log:` options). The active-TC flag (M1) and the `check` action (M6) use the same path. |
| Layer → MCS: ack-able alerts | `BatchSetParameterValues` on layer-owned parameters with alarm limits | Raises normal MCS alarms that operators ack in the MCS (E5, M8). `CreateEvent` for log-only alerts. |
| Layer → MCS: heartbeat | A layer-owned parameter written every few seconds | An MCS-side watchdog alerts when it goes stale (M10, E10). |

Protobuf framing is the WebSocket subprotocol `"protobuf"` (`WebSocketFrameHandler.java:74`); `yamcs-client` already uses it.

Rejected:
1. **Layer inside the MCS JVM:** breaks MCS-DEC-040/041 (layer down while the MCS runs; MCS alerts on layer down) and §2.1.
2. **Unix socket or shared memory:** same host only. The layer must also reach the other MCS (TC failover) and run a standby in the other centre (R7.3.11), so it needs a network protocol anyway. Message rate is a few per second; the latency gain buys nothing.
3. **gRPC:** Yamcs does not serve it; a second server in the MCS to maintain.
4. **Broker (MQTT, NATS, Kafka):** one more component to run and fail in an air-gapped site.

Open points:
1. **Cadence.** The 1 s snapshot is fine against lead times of seconds. If sub-second reaction is needed, add an on-change push in `LinksApi` (small change).
2. **Packaging.** Hosts are three machines shared by all ground-segment services (E1); which one runs the layer is deferred with P1. Run the layer and the MCS as **separate containers**, not two processes in one container: a container restart would stop both and remove the MCS-DEC-040 fallback, which needs the MCS up while the layer is down.
3. **Access.** A layer service account in each MCS with `ControlLinks`, `ReadLinks` and write access to its own parameters. TLS for the cross-centre connection.

### 2.5 Link kinds per mission
The set of link kinds is per mission (user, 2026-12-07). TM and TC are always there. The current mission also has CFDP and monitoring; a new mission may have more, fewer or different ones. Neither the MCS nor the layer names any kind other than TM and TC in code. Each other kind is an entry in a **kind catalog** in the deployment config (L2), and the layer reads the role of each link from it.

| Catalog field | Meaning | TM | TC | CFDP (current) | Monitoring (current) |
|---|---|---|---|---|---|
| `window` | `downlink`: on from `AOS - lead` to `LOS + offLag` at every booked antenna. `uplink`: commanding MCS only, stations with uplink enabled, moves with TC | downlink | uplink | uplink | downlink |
| `lead` | Which lead time applies | `tmLead` | `tcLead` | `tcLead` | `tmLead` |
| `activeGate` | Covered by the active-TC gate (M1) | no | yes | yes | no |
| `readyForAos` | Must be connected for "ready for AOS" (§2.3) | yes | yes, if uplink booked | yes, if uplink booked | no |
| `noFramesWatch` | R7.3.12 watch (M11, L3) | yes | no | no | no |

TM and TC values are fixed. CFDP and monitoring values are assumptions (decisions log `LNK-K2`, `LNK-K3`).

Rules:
1. **TM and TC must exist.** L2 validation refuses a catalog without them. A single station may still lack TC (uplink disabled, R7.2.15).
2. **A kind is a link only where the provider gives it a connection** (MCS-DEC-007). KSAT CFDP uplink rides the TC link and CFDP downlink rides TM, so a KSAT station has no CFDP link. Each provider template lists the catalog kinds it serves as separate links.
3. **Gate and uplink kinds.** The M1 gate is already kind-agnostic: any link that sends commands can carry it, and only one gated link per TC stream is active. Two layouts work:
   - (a) **Preferred:** a station's uplink kinds as sublinks of one gated parent. One `:activateTc` moves every uplink kind of the station at once.
   - (b) One top-level gated link per uplink kind. A TC move is then one call per kind and not atomic across kinds. Links of different kinds must sit on different TC streams, or activating one deactivates the other.
4. **Metadata.** M7 `kind` is a name from the catalog, not an enum.
5. **Generated config.** Templates (E7, L10) are per provider and kind. A kind the provider offers but the mission catalog lacks is not generated.

## 3. MCS (Yamcs) work items
| # | Item | Why | Code fact (checked) |
|---|---|---|---|
| M1 | **Active-TC gate.** A per-link flag, separate from enabled, settable through the API. `isCommandingAvailable()` returns true only when enabled **and** active. Refusal reason names "no active TC link" (R7.4.10). The flag must cover every uplink kind of the station together (TC, and CFDP where the mission and provider have a CFDP link; §2.5). Not persisted in the memento: after an MCS restart nothing is active until the layer sets it. Readable in `ListLinks` (the layer resumes from it, R7.3.9). Settable by operators in the MCS web UI as well as the API (fallback, R7.8.7), with an audit `log:` option like `EnableLink`. | R7.1.4, R7.4.1, R7.4.2, R7.4.4, R7.4.10, R7.3.9, R7.8.7 | **Built 2026-12-07 on `feat/link-management`.** Opt-in per link: `tcActiveGate: true` (default false, so other links are unchanged). `LinkManager.TcStreamSubscriber.onTuple` skips enabled links that are not active and fails the command with `no active TC link` when that is why nothing sent. State is in `LinkManager` memory only (not the memento). API: `POST /api/links/{instance}/{link}:activateTc` and `:deactivateTc` (`ControlLinks`, `log:` audit); `LinkInfo.tcActiveGate` and `LinkInfo.tcActive` in `ListLinks`, `GetLink` and the `links` websocket. Web UI: buttons on the link page, a menu entry and a "TC active" column on the link list. Java client: `activateTcLink`, `deactivateTcLink`. CFDP is covered: its PDUs reach the links through a TC stream, so the same gate applies; sublinks follow a gated parent. The gate checks only that the link sends commands, so it works for any uplink kind (§2.5 rule 3). One active link per TC stream (R7.4.1): `:activateTc` on a link deactivates the other gated links on its TC stream in the same step, marking the new one first, so a TC move is one call with no moment without an active link and released commands are not failed (R7.4.4). Two active links inside one MCS can no longer happen; across the two MCSes they still can (P10). Test: `TcActiveGateIntegrationTest`; simulator e2e `examples/pus-frames/tests/test-two-stations.py` (two station TC links into one simulated receiver; added 2026-12-07); docs: `docs/server-manual/links/index.rst`. |
| M2 | **TM de-duplication before processing.** First copy wins; later copies counted per link but not processed. Key must work for stored TM dumps with old gentimes. | R7.3.1, R7.3.3 | **Built 2026-12-07 on `feat/link-management`** (plan: [tm-dedup-plan.md](tm-dedup-plan.md)). Before: no duplicate handling in `StreamTmPacketProvider` or `tctm/`; only the archive dropped duplicate rows. Now opt-in per TM stream in `streamConfig`: `deduplicate: true`, `deduplicateWindow` (s, default 60), `deduplicateMaxEntries` (default 500 000). `LinkManager.processTmPacket` drops a packet whose bytes (128-bit murmur3 hash) already arrived on the same stream within the window, before `emitTuple`, so processor, archive and packet subscribers all see one copy. The window runs on reception time, so stored TM with old gentimes works the same. Per-link `LinkInfo.duplicateCount` in `ListLinks`, `GetLink` and the `links` websocket (an aggregated link sums its sublinks, so a frame link shows its VCs' duplicates); reset with the link counters; "Duplicates" column and field in the web UI. Frames per path including duplicates stay `dataInCount` (M11). Tests: `TmDeduplicatorTest`, `TmDeduplicationIntegrationTest`, simulator e2e `examples/pus-frames/tests/test-two-stations.py` (two stations, also covers M1); docs: `docs/server-manual/data-management/streams.rst`, `links/index.rst`. Mission config must turn it on for its TM streams. |
| M3 | **Shared counters across station TC links.** Every station TC link of a satellite must share one PUS seq counter (`seqCounterName`) and one SDLS/ARSN state per security association. Otherwise each antenna switch changes the sequence the satellite sees. | R7.4.4 (nothing lost at a switch) | On master the counter is per link by default (feasibility §2). SDLS ARSN storage unchecked (V5). |
| M4 | **Provider link classes on master:** TCP client (KSAT TM/TC), shared socket per antenna for TC+CFDP, websocket monitoring, MQTT v3 (LeafSpace), MQTT v5 + mutual TLS (RTD-API) with one shared connection per server, STC block envelope, TC session handshake. A break in a shared connection shows on every link using it. This list is the current mission's; a new mission builds the classes for the kinds and providers it has (§2.5), TM and TC always. | R7.6.2, R7.4.9, G6 | Master has only UDP transports in the composition model (analysis §0). ff-mcs classes are reference. |
| M5 | **TC session state as link status.** "Connected" for a session provider = session open. Expose `not open / opening / open` and the owning MCS in link detail. Close or re-init on failover. | R7.4.8, R7.4.9, R7.6.13 | — |
| M6 | **Pre-AOS check as a link action.** Each provider link implements a `check` `LinkAction` (VPN/host reachable, broker login, RTD-API TLS handshake). The layer calls `POST …/links/{link}/actions/check`. Provider code and credentials stay in the MCS; the layer stays provider-free. | R7.3.2 ("use the MCS's link for that path"), R7.8.6 | `AbstractLink.addAction` and `RunAction` exist. |
| M7 | **Link metadata** in the link spec, returned by `ListLinks`: `station`, `provider`, `kind`, `satellite`, `uplink`. `kind` is a free name from the mission's kind catalog (§2.5), not an enum. The layer builds its station map from this instead of name parsing. | R7.2.5, R7.2.10 | `LinkInfo` has no such fields. |
| M8 | **Alerts into the MCS.** The layer gets its alerts into each MCS instance as events (and, where an operator ack is needed, alarms). Push or pull is E8. | R7.3.2 (ack), R7.6.5 to R7.6.7 | Events API exists; ack-able layer alerts need an alarm path (decision E5). |
| M9 | **Operator fallback rights** (reversed 2026-12-01; was "only the layer has `ControlLinks`"). The layer's service account and the operator roles allowed by config both get `ControlLinks`. Keeping to the layer in normal operation is an SOP, not enforced. Each operator link action is logged with who and when. | R7.8.3, R7.8.7; MCS-DEC-040, MCS-DEC-041 | `ControlLinks` is a server-wide system privilege (`SystemPrivilege.java:103`), so the fallback is not limited per satellite (R7.8.4 applies only in the layer). Enable, disable and `RunAction` are already audited with the user: `log:` options in `links.proto`, written by `RouteHandler.createAuditRecord`. |
| M11 | **Frame counts on every TM link.** Received = frames read from the transport, before decoding; valid = frames that pass decoding and checks. Both readable through the links API under fixed names, for every provider link (M4). For RTD-API, DUMMY TM blocks (data-break markers, ST-D-23) must not count as received, or they hide a dead path. | R7.3.12; MCS-DEC-042 | Received exists: `dataIn(1, …)` feeds `dataInCount` (`AbstractLink.java:278`, `LinkInfo.dataInCount` at `links.proto:161`), but only `UdpTmFrameLink:92` and `ComposedTmFrameLink:57` call it. Valid exists as `validFrameCount` in `AbstractTmFrameLink` (:30, :168), but reaches the API only as the display key `"Valid frames"` in `extra`, set by those two subclasses (`UdpTmFrameLink:126`, `ComposedTmFrameLink:134`). Move it to the base class under a stable key or a typed field. |
| M10 | **Layer-down alert in each MCS.** Each MCS detects within a configurable time that the layer has stopped and raises an alert for operators. The alert must come from the MCS side, since the layer cannot report its own death. | R7.3.8; MCS-DEC-041 | New. Mechanism is E10. |
| M12 | **Command handover and reconciliation between MCS instances.** Requirement: at a failover the backup MCS resumes uplink from the primary's last released command, with the unsent queue entries, the PUS-11 time-tag queue and the sequence and ARSN counters (M3), so nothing is lost or sent twice. After the pass, or after the anomaly is fixed, the two MCSes reconcile command history, queues and counters; differences go to the operator. Check: e2e test that fails over mid-pass with commands queued and time-tagged commands pending, then asserts no loss, no duplicate uplink, an unbroken sequence on the satellite side, and an empty reconcile report. | P3; R7.4.6 | New. Queues are in memory only (`CommandQueue.java:35`, `ConcurrentLinkedQueue`). `ReplicationMaster` (:62) / `ReplicationSlave` (:57) copy named streams, e.g. command history, one way with no compare step; they do not cover queues, the time-tag queue or counters. |

## 4. Layer work items
| # | Item | PRD |
|---|---|---|
| L1 | Pass source adapters behind one model (`passId, satellite, station, provider, aos, los, uplink, status`): Pass Mgmt first, Pixxel MPS later. The pass cache answers queries over a time range, for the timeline. | R7.1.6–R7.1.8, R7.6.19, MCS-DEC-004 |
| L2 | Deployment config: satellite → {primary MCS, secondary MCS, instance}, pass station name → MCS station, kind catalog (§2.5), lead times, retry policy, per-provider sandbox/production. Validated before apply (catalog must hold TM and TC), versioned, audited. | R7.2.6, R7.2.11 |
| L3 | Reconciler (§2.2) with per-satellite isolation, retry policy, and restart recovery that takes the MCS link state as truth (§2.2, "On a layer restart"). No-frames watch: for each connected TM path after AOS, alert when the received or valid count (M11) has not grown for the configured time; clear when it grows. | 7.1, 7.3, 7.4, R7.3.9, R7.3.10, R7.3.12 |
| L4 | Manual actions: Move TC (only in-pass, connected antennas), MCS failover with stop-and-confirm, one confirmation step each. | R7.5.2–R7.5.4 |
| L5 | MCS health watch: heartbeat to each MCS; alert in the layer and the other MCS within a configurable time. | R7.3.6 |
| L6 | View API (paths, pass states, queue state, counts, session state, station monitoring, next two passes) and action API. Subscribes to the MCS `links` websocket (1 s snapshots) rather than polling. Adds: fleet list per mission with state, TC path, commanding MCS, downlink paths, next AOS and open alerts, default severity order and sort by any column; alerts filterable by satellite; a read-only TC path status endpoint for MOS. V2: per-pass link characteristics where the provider gives them. | R7.6.x, R7.6.14–R7.6.20 |
| L7 | AuthN, RBAC per mission and satellite, configurable roles; secrets as references only. | R7.8.4–R7.8.6 |
| L8 | Persistent, append-only audit and action log: every link action, automatic or manual, with what, link, when, who or which rule, and result; failures with reason, station and provider. A change to a past entry is detectable (E9). Retention configurable. In a form a dashboard can read later. | R7.7.1–R7.7.4, US-26, US-28 |
| L9 | Dry-run mode: full decisions logged, no MCS writes. | 7.9, US-15 |
| L10 | Station change requests: a page in the layer frontend with an add form, a section per provider (Appendix A fields plus a station name; fields for each catalog kind the provider serves, §2.5), removal view of current stations and links, uplink/downlink toggles per station. States: raised → approved / rejected / revoked. On approval, generate and write every affected config (both MCS instances, layer station map; E7), then show the engineer the remaining actions, including the MCS restart. Every step audited (L8). | R7.2.13–R7.2.18, MCS-DEC-036 |
| L11 | Standby layer instance that takes over when the active one stops; shares the state store (E2). | R7.3.11 (S), P1 |

## 5. Gaps the PRD leaves open

### 5.1 Questions for the PM
| # | Gap | Why it matters | Proposed answer |
|---|---|---|---|
| P1 | **Layer placement across centres.** Partly answered 2026-12-01: a standby instance is now R7.3.11 (priority S), and operators can act in the MCS while the layer is down (R7.8.7). Still open: where active and standby run when there are two control centres. | If both sit with the main MCS and that centre fails, failover to the redundant MCS falls back to manual MCS actions. | **Deferred 2026-12-07:** system and deployment architecture is still TBD. Earlier lean, kept for reference: active in one centre, standby in the other, replicated state store. |
| P2 | ~~Layer down at the LOS of the TC pass.~~ **Answered 2026-12-01 (MCS-DEC-041):** each MCS alerts when the layer stops (R7.3.8) and operators take over link actions in the MCS (R7.8.7). The expiry-flag proposal is dropped: it would also expire TC links operators mark active in the fallback. | — | — |
| P3 | **Command handover and reconciliation at an MCS failover.** R7.4.4 moves work in flight only for an antenna switch. | With no active TC link, the old MCS fails each queued command as it is released. Nothing says which MCS holds the truth for command history, queues and counters after the switch. | Expected behaviour: the backup MCS resumes uplink from where the primary stopped. (1) The stop blocks the old MCS's command queues, so commands hold rather than fail. (2) The backup takes the unsent commands (queues, PUS-11 time-tag queue) and the sequence and ARSN counters (M3), so nothing is lost or sent twice. (3) After the pass, or after the anomaly is fixed, reconcile command history, queues and counters between primary and secondary; differences go to the operator to confirm. |
| P4 | **Sequence and ARSN continuity across an antenna switch**, not only across an MCS failover (MCS-OQ-005 covers only failover). | Per-link counters break the sequence the satellite sees at every switch. | Engineering rule M3; state it as a requirement under 7.4. |
| P5 | **TM-only second antenna.** R7.4.1 and R7.4.11 assume the next pass has a TC path. | TC could be "moved" to an antenna with no uplink. Since R7.2.15 a station can also have uplink disabled. | TC moves only to a pass booked for uplink at a station with uplink enabled; else to the next such pass. |
| P6 | Empty sections: 1, 8, 9, 11; section 6 holds only the MPS definition; theme 7.9 has no numbered requirements. Theme 7.7 answered 2026-12-01 (R7.7.1–R7.7.4). | No acceptance criteria or edge cases to test against. | Engineering drafts edge cases from P8, P10 and the §2.2 restart rule. |
| P7 | **Time source.** Lead times, AOS and LOS comparisons assume the layer, MCS and MPS share a clock. | Air-gapped network, no public NTP. | Add a dependency (section 8): a site time server; the layer alerts on clock offset. |
| P8 | **MCS restart in a gap** (MCS-DEC-035; now an engineer action after a station change, R7.2.18) also clears the active-TC flag and drops the ISTRAC session. | After the restart the layer must re-apply state before the next pass. R7.3.9 covers only a layer restart. | The layer treats an MCS restart as fresh actual state and reconciles normally; add an edge case. |
| P10 | **Conflicting MCS state at layer restart.** R7.3.9 says a TC link marked active while the layer was down counts as a manual TC switch. It does not say what a TC link active on the **other** MCS means, or TC active on two links. | The layer would either undo an operator's choice or keep two uplinks. | TC active on the non-commanding MCS = manual MCS failover, sticky (R7.5.3). More than one active TC link per satellite = critical alert; the layer changes neither. Inside one MCS this cannot happen any more (M1 allows one active link per TC stream); it remains possible across the two MCSes. |
| P11 | **Severity levels for the fleet view.** R7.6.17 sorts by critical, warning, in pass, idle, but only R7.3.2 names an alert severity. | The default order cannot be built or tested. | Satellite state = highest open alert. Critical: check failing, link failed in pass, no TC path in an uplink pass, MCS not responding, layer-down, connected TM path with no frames (R7.3.12). Warning: retrying, automatic TC switch, late turn-on after restart. Configurable per alert type. |
| P12 | **Action on a connected TM path with no frames.** R7.3.12 only alerts. Operators fix the KSAT case today by turning the link off and on. | Without an action, the path stays dead until an operator acts, and TM is lost meanwhile. | V1: alert only, as decided. Option, off by default: the layer cycles the link once, logs it (R7.7.1), and keeps the alert until frames arrive. |

### 5.2 Engineering decisions to make
| # | Decision | Lean |
|---|---|---|
| E1 | Layer runtime and language. | Java service using the Yamcs Java client, so it can share proto types and the team's code base. Separate process and container from the MCS. Hosts: three machines, shared by all ground-segment services and allocated per their needs; which machine runs the layer and its standby is deferred with P1. |
| E2 | Layer state store (overrides, commanding MCS, alert acks, audit). | Embedded DB with replication to the standby (P1). No cloud services (R7.2.1). |
| E3 | How "connected" is decided per provider. | §5.3 proposal. |
| E4 | ~~How the layer tags TM/TC with pass id (theme 7.7).~~ **Dropped 2026-12-01:** MCS-DEC-038 removes TM/TC tagging from theme 7.7. The `(link, passId, from, to)` intervals still fall out of the action log if needed. | — |
| E5 | Alerts needing an operator ack (R7.3.2) inside the MCS. | Layer-owned alarm state, mirrored into each MCS as an event plus an alarm the operator can ack: layer-owned parameters with alarm limits, written with `BatchSetParameterValues` (§2.4). |
| E6 | De-duplication key for M2. | **Decided 2026-12-07:** 128-bit hash of the packet bytes, window on reception time (tm-dedup-plan §Key). Works for stored TM and for packets without a time field; independent of the preprocessor. Still to do: verify against a real stored dump received over two stations. |
| E7 | How an approved station change reaches every config (R7.2.17). | **Decided 2026-12-07:** the layer frontend has a page where the user enters what a new connection needs. The layer then imports and formats that into each MCS's config and makes the link usable; nobody edits MCS config by hand. One generator renders MCS link blocks and layer station records from per-provider, per-kind templates (§2.5) plus the station record (the profile/station shape of feasibility §5.2). Output versioned. Yamcs reads instance YAML only at start or restart (feasibility §1), so writing is safe any time and takes effect at the R7.2.18 restart. Which host holds each MCS's files follows placement (P1, deferred). |
| E8 | Status and alerts to the MCS: push or pull (MCS-DEC-037). | Push, as events and alarms on each change (M8). Station monitoring already lands in the MCS through its own monitoring links (M4), so R7.6.4 needs no forwarding by the layer. That holds only for a mission with a monitoring kind (§2.5); without one, R7.6.4 has no source (open). Transport in §2.4. |
| E9 | Tamper detection for the audit log (R7.7.3). | Hash chain over entries; periodically copy the head hash outside the layer's store. |
| E10 | How each MCS detects the layer has stopped (M10). | Layer heartbeat into each MCS every few seconds; an MCS-side watchdog raises the alert when it stops for the configured time. The heartbeat is a layer-owned parameter (§2.4). |
| E11 | Protocol between the layer and each MCS. | Existing Yamcs API via `yamcs-client`: WebSocket (protobuf) for link snapshots, alarms and events; HTTP for link calls, parameter writes and events. Detail and rejected options in §2.4. |

### 5.3 Proposed answers for Appendix A
Proposals for the rows the PRD leaves TBD; to confirm with each provider.

| Row | KSAT | LeafSpace | ISTRAC nominal (RTD-API) |
|---|---|---|---|
| What "connected" means | TM: TCP socket to the antenna host up. TC: shared TC/CFDP socket up. | TM: subscribed on the broker. TC: broker connection up (we cannot see the station). | TM: MQTT v5 connected and subscribed to the station topic. TC: TC session init acknowledged. |
| How the check relates to connecting | Separate: check (VPN, host, KOGS login) runs before the connect lead. | Separate: broker login check. | TLS + login check is separate; the session cannot be checked ahead, so it is the connect step itself. |
| Earliest connection before AOS | Any time (socket is idle until data). | Any time. | Depends on ST-Q-47 (session before AOS). |
| Fields needed to add a station | _In the PRD:_ station code and host IP; ports from the KSAT template. | _In the PRD:_ none per antenna; NORAD ID per satellite. | Proposal: station name as it appears in pass details, which is the `<station>` topic segment (ST-D-11, ST-D-17); uplink yes/no. Host and credentials belong to the RTD-API server, set once, not per station. |

## 6. Register changes for the feasibility plan
Applied to feasibility §6 on 2026-12-01; the P- and E- items below are now in its register (§6.1, §6.1a).

- **D1:** answered 2026-12-01 by MCS-DEC-027 (controller model; no gateway).
- **Q2, Q3:** dropped (gateway only).
- **Q4:** superseded. Pass Mgmt is the pass source; where the layer runs is §5.2 E1 and §5.1 P1.
- **Q9:** still open. R7.4.10 gives the reason text; the status ICD mapping is unchanged.
- **Q11:** now required, not optional: all station TC links of a satellite share counters (§3 M3).
- **Q12, Q13, V1, V2, V5:** still open and still block TC design.
- **V4:** re-scope to Option B minus add/remove, plus M1 to M12 and L1 to L11.

Second pass, 2026-12-01 (MCS-DEC-036 to MCS-DEC-041), applied to feasibility §6:
- **P2:** answered (MCS-DEC-041). **E4:** dropped (MCS-DEC-038). Both moved to §6.5.
- **P1, P5, P6, P8:** reworded as above. **P10, P11, E7 to E10:** added.
- **Q9:** the MOS half is settled (MCS-DEC-037: MOS pulls from the layer). The UMACS status path is still open.
- **Station additions** (§6.5): now reviewed requests in the layer that write the config (MCS-DEC-036).
- **MCS-DEC-042:** P11 reworded; P12 added.
- **E11** (layer to MCS protocol, §2.4): added here 2026-12-01; not yet in the feasibility register.

Third pass, 2026-12-07, applied to feasibility §6:
- **P3:** reworded to the expected behaviour (backup resumes from the primary's last released command; reconcile after the pass or anomaly fix); now points to M12.
- **M12:** added (§3). Feasibility §6.3 gets check **V6**; **V4** now covers M1 to M12.
- **P1:** deferred; system and deployment architecture still TBD.
- **E1:** hosts are three machines shared by all ground-segment services.
- **E7:** decided; moved to feasibility §6.5. A layer frontend page collects the new connection's details; the layer imports and formats them into each MCS's config and makes the link usable. L10 and §1 point to it.
- **M1:** built on `feat/link-management` (§3 M1): `tcActiveGate` link option, `:activateTc` / `:deactivateTc` API with audit, `tcActive` in `ListLinks`, web UI controls, integration test. One active link per TC stream with an atomic switch (R7.4.1, R7.4.4). §1 rows, P10, §7 step 1, feasibility §4 point 3 and P10, review §2 and P10 updated.
- **Link kinds per mission** (§2.5, user 2026-12-07): TM and TC always; CFDP, monitoring and others per mission. Feasibility verdict and §5.1 channel-kind row now say the four kinds are the current mission's. Decisions log gets `LNK-K1` to `LNK-K3`.
- **M2:** built on `feat/link-management` (§3 M2, [tm-dedup-plan.md](tm-dedup-plan.md)): `deduplicate` TM stream option, per-link `duplicateCount`. **E6** decided (packet-bytes hash, reception-time window) and moved to feasibility §6.5. §1 row, §7 step 2, review §2 M2 and E6 updated. Decisions log gets `LNK-M2a` (default window).
- **Simulator e2e for M1 and M2:** the simulator can act as several ground stations (`frame.tmExtraPorts` copies every TM frame; `frame.tcExtraPorts` adds uplink ports into one receiver). New `pus-frames-2gs` instance and `test-two-stations.py`. The e2e showed that frame links count duplicates on their VC sublinks; an aggregated link now sums its sublinks. COP-1 is off there: per-station FOPs desynchronise the on-board FARM at a TC switch, which belongs with M3 (shared counters) and M12.

## 7. Verification
1. Active-TC gate (M1, built): `grep -n "tcActiveGate\|NO_ACTIVE_TC_LINK" yamcs-core/src/main/java/org/yamcs/management/LinkManager.java`; `grep -n "activateTc\|deactivateTc" yamcs-api/src/main/proto/yamcs/protobuf/links/links.proto`; run `mvn test -pl tests -Dtest=TcActiveGateIntegrationTest`.
2. TM de-duplication (M2, built): `grep -n "TmDeduplicator\|duplicateCounts" yamcs-core/src/main/java/org/yamcs/management/LinkManager.java`; `grep -n "DEDUPLICATE" yamcs-core/src/main/java/org/yamcs/StreamConfig.java`; run `mvn test -pl yamcs-core -Dtest=TmDeduplicatorTest` and `mvn test -pl tests -Dtest=TmDeduplicationIntegrationTest`.
3. `ControlLinks` is a system privilege: `grep -n ControlLinks yamcs-core/src/main/java/org/yamcs/security/SystemPrivilege.java`.
4. No `addLink`/`removeLink` on `LinkManager`: `grep -n "public .*Link(" yamcs-core/src/main/java/org/yamcs/management/LinkManager.java`.
5. Link actions are audited with the user (M9): `grep -n "log:" yamcs-api/src/main/proto/yamcs/protobuf/links/links.proto` shows `EnableLink`, `DisableLink`, `ActivateTcLink`, `DeactivateTcLink` (M1), `RunAction`; `grep -n createAuditRecord yamcs-core/src/main/java/org/yamcs/http/RouteHandler.java`.
6. Frame counts on TM links (M11): `grep -rn -E "dataIn\(1|Valid frames" yamcs-core/src/main/java/org/yamcs/tctm/ccsds/` shows only `UdpTmFrameLink` and `ComposedTmFrameLink`.
7. No cross-instance command handover (M12): `grep -n ConcurrentLinkedQueue yamcs-core/src/main/java/org/yamcs/commanding/CommandQueue.java` (queues in memory only); `grep -n '"streams"' yamcs-core/src/main/java/org/yamcs/replication/Replication*.java` (one-way stream copy, no queue or counter state).
8. Two-station simulator e2e (M1, M2): `./run-example.sh pus-frames --data-dir yamcs-data`, then `python3 examples/pus-frames/tests/test-two-stations.py` (instance `pus-frames-2gs`; simulator options `frame.tmExtraPorts`, `frame.tcExtraPorts`).
9. Gate is kind-agnostic (§2.5 rule 3): `grep -n "instanceof TcDataLink" yamcs-core/src/main/java/org/yamcs/management/LinkManager.java` shows the only check on a gated link; `grep -n getTcActivePeers yamcs-core/src/main/java/org/yamcs/management/LinkManager.java` shows peers are found per TC stream.
