# Tasks

## 1. Hardware facts (owner needed)

- [x] 1.1 Connect the camera in USB mode to the phone. Record the volumes, folder access, file dates, sizes and read speed. Two volumes, card and internal memory, each with `DCIM`; access granted through the folder dialog; the same 79 files as over Wi-Fi; about 32 MB/s including verification.
- [x] 1.2 Measure download speed over the camera's Wi-Fi with the screen on and off. 14–17 MB/s with the screen on, 14–16 MB/s with it off.
- [x] 1.3 Delete one disposable clip named by the owner over Wi-Fi and one over USB. Confirm that only they are gone and the camera still lists the rest. Both confirmed in the camera's own list.

## 2. Export core

- [x] 2.1 Add the export record. Test same name without a record, changed size, same path and size with different content, unreadable samples and a record from the other connection.
- [x] 2.2 Add planning: space under the limit, reserve, oldest first. Test an exact fit, one byte over, a first file that does not fit and no processing.
- [x] 2.3 Add the run: transfer, verification, optional removal, processing, saved progress. Test connection loss, limit reached, restart in each stage and removal turned off.

## 3. Connections

- [x] 3.1 Add the Wi-Fi source on the existing session and resumable download.
- [x] 3.2 Add the USB source on a granted document tree. Test unplugging during a file, a revoked grant and two volumes. Done on an emulator with a virtual drive: listing, copying, unplugging during a file, app killed by Android, continuing, removal. Access withdrawn in Android settings while the plan was shown: the run stops with an explanation, the next start asks again and copies the files. Two volumes work on the camera.

## 4. Interface

- [x] 4.1 Add the scenario list and editor, the plan screen and the progress screen with a notification, in six locales.
- [x] 4.2 Remove SMB receiving, the hotspot, the NAS profile, the USB status action and their strings, dependency and permissions. Mark `receive-camera-push` as superseded.
- [x] 4.3 Update the README and protocol map. Run the affected JVM tests, lint and the debug build.

## 5. Acceptance on the phone and camera

- [x] 5.1 Run a scenario over each connection with GPS and cutting, a set that does not fully fit, an interrupted transfer and an app restart. Done over Wi-Fi: planning 78 files, a set that does not fully fit, stopping, lost Wi-Fi, an app restart, continuing, GPS and cutting. Done over USB: 79 files, a set that does not fully fit, a drive unmounted during a file, an app restart, continuing with an identical copy, GPS and cutting.
- [x] 5.2 With the owner's approval, run with removal on for a disposable clip over each connection. Done over Wi-Fi: only the selected clip left the camera. Done over USB: only the selected original left the card. Its low-resolution copy and thumbnails stayed, so the app now deletes them too; checked on an emulator with a virtual drive, with and without access to thumbnails, and on the camera: only the clip, its low-resolution copy and two thumbnails left the card.

## 6. Separate settings

- [x] 6.1 Show the output folder always and make GPS tagging and splitting independent, with an exact part size. Keep the behavior of saved scenarios. Test the space reserve per setting and size input.
- [x] 6.2 Run on the camera: default folder with GPS and splitting, and a chosen folder alone.

## 7. One scenario for both connections, processing during the transfer, GPS estimate

- [x] 7.1 Choose Wi-Fi or USB at start. Keep the settings of scenarios saved for one connection.
- [x] 7.2 Process each moved original while the next one is copied. Checked on an emulator with a simulated camera: a normal run, a damaged video, a lost connection, a stop, processing the rest and an immediate next run.
- [x] 7.3 Estimate a missing location between two fixes within the scenario's distance. Checked on an emulator with generated telemetry: a close pair, a distant pair, a split video without GPS at its end and a lost connection between the two fixes. The note is readable in exiftool and ffprobe.
- [x] 7.5 Show the progress of every file and the transfer speed. Checked on an emulator with a simulated camera: 12 files, a damaged video, a stall, a lost connection, files of an earlier run, landscape and Russian.
- [x] 7.6 Never plan an export from a partial file list without saying so. Covered by tests on captured camera answers.
- [x] 7.7 Show the whole run in My cameras. Checked on an emulator with a simulated camera: 12 files, a damaged video, stop, dark theme, Russian, landscape.
- [x] 7.8 Give the camera to Remote when it starts to record. Checked on an emulator with a simulated camera, also with the screen off.
- [x] 7.10 Choose GPS as dji-geotag.ts does. The app and the script agree on 51 real recordings.
- [x] 7.12 Show the progress of processing, totals in files and bytes and the number of recordings on the camera. Checked on an emulator with a simulated camera: 12 files, splitting, a damaged video, Russian.
- [x] 7.13 List exported recordings with filters, let the owner export them again, and keep a history of runs. Checked on an emulator with a simulated camera: a second run with new and exported files, rotation, stop, nothing new, dark theme, Russian.
- [x] 7.14 Keep the recording time in split and trimmed videos. Checked on an emulator: five parts, a split and a trim have the original time plus their offset in the file and in MediaStore.
- [x] 7.15 Copy originals, previews or both, cut previews with their originals, and choose whether previews are removed from the camera. Checked on an emulator with generated pairs whose keyframes differ, and with a real Action 6 original: four parts have the right date, location and length.
- [x] 7.16 Mark originals and previews in the file lists and make the text sizes there consistent.
- [ ] 7.17 Copy a real preview from an Action 6. Check its keyframes at the original's cuts, its date and its telemetry.
- [ ] 7.11 Check in Google Photos that an exported video shows its place and plays on the phone. Done on a Galaxy S25: videos play, and the place shows only without an altitude in the metadata. Open: the owner's other phone, where a video did not play.
- [ ] 7.9 Press the shutter on an Action 6 during a Wi-Fi transfer. Check that the camera reports the recording and how soon GPS arrives.
- [ ] 7.4 Run on the camera over both connections and compare the transfer speed with 14–17 MB/s and 32 MB/s.
