# camera-session-structure Specification

## Purpose

Defines what must stay true while the Osmo camera media session is restructured into smaller units: the session behaves byte-for-byte and tick-for-tick as before, and its decoding and pagination rules can be verified without a camera or a socket.

## Requirements

### Requirement: Session wire behaviour is unchanged
The camera media session SHALL send the same DUML frames, with the same payload bytes, in the same order and with the same pacing, for registration, playback entry, list queries, transfer release/proceed, group expand, delete, favourite and highlights as it did before the restructuring. No command, counter, timeout or retry limit SHALL be added, removed or changed.

#### Scenario: Newest-page load sends the same frame sequence
- **WHEN** a scripted camera replays a captured newest-page answer to a first load
- **THEN** the session sends the SD list query, the SD release, the internal list query and the internal release in that order, each byte-identical to the frames the previous implementation sent

#### Scenario: A delete without a reply is never re-sent
- **WHEN** an inline delete gets no reply from a scripted camera
- **THEN** the session verifies by re-listing and sends the delete command exactly once

#### Scenario: Request counters keep advancing across calls
- **WHEN** two deletes and two favourites are issued in one session
- **THEN** each command's request counter increases by one per request, independently for delete and favourite

### Requirement: Decoded file lists are unchanged
For every captured manifest the project holds, the session SHALL decode the same records with the same field values, store attribution, handle fit, delete eligibility and star flags as before, and SHALL emit the same diagnostic log lines for that decode.

#### Scenario: Golden snapshots still match
- **WHEN** every manifest fixture is decoded
- **THEN** each decoded record equals its committed golden line, and the record count per fixture is unchanged

#### Scenario: Per-store split is unchanged
- **WHEN** a raw two-store capture is split by request counter
- **THEN** each store's declared count, record count, end-marker flag and ended flag match the values recorded before the restructuring

#### Scenario: Diagnostic log text is preserved
- **WHEN** a fixture is decoded with a log collector attached
- **THEN** the collected `datalink:` lines equal the lines recorded before the restructuring

### Requirement: Pagination outcomes are unchanged
The session SHALL advance each store's cursor, de-duplicate across pages, latch finished stores and decide whether older files remain exactly as before, including the truncated-page, unanswered-store and debug-flag behaviours.

#### Scenario: Each store pages on its own cursor
- **WHEN** a page holds records for both stores
- **THEN** each store's next cursor is the oldest handle in its own slice below its current cursor, and a store with nothing older keeps its cursor

#### Scenario: A truncated page is not the end of the library
- **WHEN** a store's answer declared more records than arrived
- **THEN** the session reports more files available and re-asks rather than finishing

#### Scenario: Debug flags still apply
- **WHEN** the page-size or force-walk debug flag is set before a page is requested
- **THEN** the list query carries the overridden record count, and paging continues while a cursor moves

### Requirement: Public session contract is unchanged
The camera media session SHALL keep its constructor signature, its media-session operations (list, next page, burst expand, highlights, delete, favourite, keep-alive, close), their threading rules and the three debug flags, so no caller outside the camera package changes.

#### Scenario: Callers compile untouched
- **WHEN** the application is built after the restructuring
- **THEN** the UI layer and the drone session compile without edits to their sources

#### Scenario: Operations that tear down the keep-alive stay mutually exclusive
- **WHEN** a page fetch and a favourite are requested from two threads
- **THEN** they run one after the other on the same lock, never interleaving socket teardown and re-registration

### Requirement: Decoding and rules are verifiable without a socket
Manifest decoding, list-frame classification, list and command payload construction, status-frame scanning and pagination rules SHALL be callable from JVM unit tests without constructing a session or opening a socket. List and command flows SHALL be testable against a scripted stand-in for the camera link.

#### Scenario: Decode a fixture directly
- **WHEN** a unit test passes captured manifest bytes to the decoder
- **THEN** it receives the decoded records without any session object existing

#### Scenario: Drive a flow with a scripted link
- **WHEN** a unit test runs the delete or list flow against a scripted link that records sends and replays datagrams
- **THEN** it can assert the exact frames sent and the value returned
