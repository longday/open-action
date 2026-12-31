# Design

## Context

RtmpForm currently writes a single set of credentials at Start. RtmpCoordinator reads it back, owns the session generation and retains only the latest translated step. RtmpStreamer already emits the boundaries of most setup operations. Files has a compact timing table, but its access-point and download stages do not describe a camera joining an external network.

## Goals / Non-Goals

Keep one phone-wide collection, matching the scope of existing preferences. Let users prepare profiles offline. Keep protocol commands, retries, Stop handling and video options independent of profile management. No cloud sync, credential export or historical timing database.

## Decisions

- Keep the collection and selected stable ID together in camera preferences. Use an ordered list with IDs rather than names as keys so renaming cannot break selection. Reject duplicate names after trimming and case folding. Do not trim passwords or change an SSID's meaningful spaces. Save a draft only on explicit Save; never use the previous profile as a fallback for a missing selection.
- Show a name picker, New, Edit and Delete above video options. Use a separate editor with Save and Cancel. Deletion names only the profile. The URL may contain a stream key: display it only in the editor, as requested, rather than extending the older masked-URL convention. Disable suggestions on URL and network inputs. Re-mask the password when the editor opens.
- Pass one immutable selection to the coordinator at Start rather than rewriting the legacy keys. Keep camera-specific options resolved from the active model. Do not route standalone Stop through profile validation. Reconcile the parallel `longday/stop-guard` form changes before integrating; this change does not resolve the separate receiver-loss defect.
- Use typed startup steps, not translated string comparisons. Track monotonic timestamps in the coordinator per session; the form renders a Files-style compact list with one current row, elapsed durations and total. Pairing approval stays within pairing. Combine both preparation commands in one row. Ignore duplicate step events, skip unsupported stabilization and freeze on Start acknowledgement, cancellation or error. Refresh only while visible and running. Preserve the existing status banner and safety warnings.

## Risks / Trade-offs

- Visible URL keys can be seen by bystanders → never echo the URL outside the editor or log profile contents. Use synthetic data for screenshots.
- A deleted profile could reappear after upgrade → distinguish a saved empty collection from an absent store. Do not silently select another destination.
- Delayed callbacks could complete a newer attempt → use the existing session generation guard and test out-of-order events.

## Migration Plan

On first access, migrate any saved `rtmp_url`, `rtmp_ssid` and `rtmp_psk` into one localized default profile; require incomplete entries to be corrected before Start. Write collection, selection and removal of the three old keys in one preference edit. Leave resolution, quality and stabilization untouched. Older binaries cannot read profiles; downgrade requires re-entering a destination. Never recreate old credential copies for rollback.
