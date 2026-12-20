# Open Action: Action 6 import guide and test plan

Open Action can copy JPEG photos from a DJI Osmo Action 6 to the phone's shared `Pictures/Action6` folder. The importer only reads from the camera. It never edits or deletes originals.

## Setup and availability

**Import Action 6 JPGs automatically on Offload** is off by default. Open Action remembers the setting between sessions. The current dashboard hides the camera selection screen that contains this setting. You cannot enable it or start Offload from the dashboard. Neither selecting a camera for remote control nor using a saved camera's launcher shortcut starts an import.

## Import limits

- **Osmo Action 6 only.** Import starts only through Offload, once per connection when the camera's first file list arrives. The setting must already be on, the camera must be identified and no other download can be running.
- **First catalogue page only.** This is the newest page the camera returns. Scrolling to older photos does not start another import.
- **JPG/JPEG only**, regardless of capitalization. The importer ignores DNG, video and other formats. If the first page has no JPEGs, nothing starts.
- **No background retry.** A failed photo gets another chance only on a later Offload connection while it is still on the first page. The importer does not discover or connect to cameras automatically with the phone locked. Do not rely on simultaneous GPS and Offload.

## Saved photos, duplicates and retries

Open Action writes to `Pictures/Action6` through Android's media library without requesting storage permission. It keeps the camera filename without its extension, adds an underscore and a 12-character identity suffix, then adds `.jpg`. For example, `DJI_0001.JPG` might become `DJI_0001_a1b2c3d4e5f6.jpg`.

Open Action remembers each photo by camera address, storage (SD card or internal) and path on the camera, not by image content. It skips photos in its import history or already present under the generated name in that folder. They count as **already saved**, even if you later remove a local copy but keep the import history.

**Reused paths (to be confirmed on a device):** If formatting a card or restarting file numbering gives a new photo the same path on the same camera and storage, the importer may skip it as already saved. Check the actual pictures before clearing a card.

Failed photos are not marked as imported. Fix the problem and reopen Offload with import enabled. If newer photos have pushed a failed photo past the first page, it won't be retried automatically.

## Reading the result

A run without failures shows a short message, for example **Action 6: 2 imported, 1 already saved, 0 failed**. If any copies fail, the **Photo import issues** dialog shows those totals, a count for each reason and up to three example filenames per reason.

| Reason | What to do |
| --- | --- |
| Storage full | Free up space on your phone and reopen Offload. |
| Access denied | Check access to Pictures/Action6 on your phone. |
| Could not save | Check phone storage and reopen Offload. |
| Transfer failed | Move closer to the camera and reopen Offload. |
| Incomplete or invalid JPEG | Try downloading these photos manually. |

Ending the camera session or closing the app during a copy interrupts the run. An interrupted run shows neither a count message nor a failure dialog. Photos already saved stay on the phone.

## Google Photos backup

After the first import, enable backup once for the **Action6** device folder in Google Photos. Google Photos handles uploads using your backup quality and mobile data settings. Open Action never receives your Google credentials. Camera Wi-Fi may have no internet, so uploads may wait until the phone reconnects to the internet.

## Build and verify

Install JDK 21 and Android SDK packages `platforms;android-36` and `build-tools;35.0.0`. Set `ANDROID_HOME` to the SDK directory. From the root of this repository, run the [debug build script](tools/build-debug.sh):

```sh
bash tools/build-debug.sh
```

The script runs JVM tests and lint, then builds the debug-signed APK at `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions runs the same command, checks the signature and application ID, and uploads the APK, SHA-256 checksum and source commit as the `open-action-debug` artifact. It does not publish a release.

## Device test plan

All steps are **device-only**. Use an Android phone, a test camera and expendable media. These checks require access to Offload with automatic import enabled; the current dashboard alone cannot provide that setup. Use previously unimported camera paths unless testing duplicates. Check the phone's `Pictures/Action6` folder after each run.

The first list combines the newest page from **each** storage location. Use a test setup with no JPEGs on the other storage for count checks. For steps 5 and 13, take the newer photos on the same storage as the older photo.

| Step | Action | Expected result |
| --- | --- | --- |
| 1 | Start Offload with two new JPGs and no other files on the card. Compare the copies with the originals. | The message says 2 imported, 0 already saved, 0 failed. Both suffixed files appear with EXIF intact. Both originals remain on the card. |
| 2 | Reopen Offload without changing the card. | 0 imported, 2 already saved, 0 failed. No extra copies appear. |
| 3 | Take one more JPG and reopen Offload with all three still on the first page. | 1 imported, 2 already saved, 0 failed. Only the new photo appears. |
| 4 | Try a first page with only DNG and video, then add a new JPG and reconnect. | No run starts the first time. Only the JPG is copied the second time. |
| 5 | Use enough new photos to span multiple pages. Open Offload, then scroll to an older JPG absent from the first page. | Only first-page JPEGs appear on the phone. Scrolling adds no copies or import message. |
| 6 | Repeat the first import separately with fresh JPGs on the SD card and internal storage. | Each run saves the new JPGs from that storage in the same phone folder. |
| 7 | Back up a spare card before formatting it. After formatting, take a different photo and compare its path with one imported before formatting. Reopen Offload. | If the path repeats, check whether the new image is skipped as already saved. Record the path, count and image found on the phone. If no path repeats, the risk remains unconfirmed. |
| 8 | Break camera Wi-Fi during a transfer without ending the session. Restore Wi-Fi and reopen Offload while the photo is on the first page. | A failed transfer shows **Transfer failed**. No partial photo is visible. The next run saves the missed photo. If the session ends, expect step 10 instead. |
| 9 | On a test phone with too little free space for a new photo, run Offload. Free space and reconnect. | A no-space error shows **Storage full**. The photo appears only after a successful retry. |
| 10 | Leave the camera session during an import. | No failure dialog or count message appears for the interrupted run. Completed copies remain. |
| 11 | Enable backup for **Action6** in Google Photos and reconnect to the internet on an allowed network. | Google Photos marks the imported photo as backed up. Open Action asks for no Google sign-in. |
| 12 | Open Offload with a different DJI camera and a new JPG. | No automatic import message appears and no file is added. |
| 13 | After a failed copy, take enough newer photos to move it off the first page before reconnecting. | The missed photo stays absent, even after scrolling to it. |

**Status:** Not yet verified on hardware.
