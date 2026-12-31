# Tasks

## 1. Saved profiles

- [x] 1.1 Implement the local profile store and migration. Test fresh, complete and partial legacy settings, repeated upgrades, empty collection after deletion, renaming and selection across restart.
- [x] 1.2 Add the localized profile picker and editor with offline creation, editing, explicit save, discard and confirmed deletion. Verify blank and duplicate names, incomplete settings, open networks, preserved whitespace, deletion of selected and unselected entries and no automatic fallback.
- [x] 1.3 Remove both masking and eye icons from the RTMP URL and network name. Verify visually with synthetic values that only the password toggles, resets on reopen and never overlaps validation messages. Update the Stream instructions in README.md.
- [x] 1.4 Start from the selected snapshot. Test switching from A to B without stale credentials or changed video settings, disabled Start without selection, competing connections and no implicit launch on edits. Preserve the existing Stop paths when integrating with stop-guard.

## 2. Startup checklist

- [x] 2.1 Emit typed startup events and capture per-attempt timings. Test progress, skipped stabilization, approval waits, retries, cancellation, errors, late callbacks and Start acknowledgement without inferring delivery.
- [x] 2.2 Render the compact checklist and total in all six locales. Verify completed times freeze, the current row advances, failed steps remain visible and Back/re-entry restores the same attempt. Document the distinction between camera acknowledgement and receiver delivery.

## 3. Integration

- [x] 3.1 Run `bash tools/build-debug.sh` and strict OpenSpec validation. Check upgrade, profile switching and layout on Samsung with the keyboard open, long URLs, both themes and no secrets in captured output.
- [x] 3.2 With a safe local receiver and camera, verify the selected profile reaches its intended destination, the checklist follows actual startup and a failed join identifies the Wi-Fi step. Verify cancel, retry, Back, Stop and no external publication.
