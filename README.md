# Open Action

**[Download the latest release](https://github.com/longday/open-action/releases/latest)** · [Debug builds of every commit](https://github.com/longday/open-action/actions/workflows/test.yml?query=branch%3Amain+event%3Apush+is%3Asuccess)

Debug builds have another signature and cannot replace a release. Sign in to GitHub to download them. Open a build run and follow the APK link for your commit in the summary. New artifacts are named `open-action-debug-<full commit SHA>`; older runs use `open-action-debug`.

Open-source Android controller and media browser for DJI cameras; the initial version supports Osmo Action 6 only. Open Action is inspired by [Osmosis by Konrad Iturbe and contributors](https://github.com/KonradIT/osmosis) (MIT, starting point [0de3bfc](https://github.com/KonradIT/osmosis/commit/0de3bfc763360c8d03ad202e32fc66f85f108ec5)) and Easy Action. It is not affiliated with DJI. No Easy Action APK or proprietary source is included.

## Current prototype

In **My cameras**, use **Add** if your camera isn't listed. Tap **Files** on its card, choose **View and choose** if asked, confirm pairing if prompted and join the camera's Wi-Fi network. If a remote session is active, disconnect it explicitly first; Back leaves it running.

The **Files** checklist shows elapsed seconds for each step and the total, alongside the previous and average times for this camera. Two bars sit below the table. The upper bar estimates progress for the current step and resets when the step changes. The lower bar tracks the whole connection, weighting steps by their average durations. Without history the upper bar pulses and the lower bar counts completed steps. A dash means no measurement yet. Only successful connections update history. Removing a saved camera clears its timings.

On supported cameras, tap **Stream** below **Files**. Create a named profile with the RTMP URL, Wi-Fi network and optional password, or select an existing profile. Your previous destination becomes the first profile. You can create, edit or delete profiles offline. The editor shows the full URL, including any stream key. Only the password is masked.

Disconnect **Remote**, choose video settings and tap **Start stream**. The checklist shows elapsed time for each step. A Start acknowledgement means the camera accepted the command, not that the receiver got video. Back leaves the stream running. Reopen **Stream** or tap its status to cancel setup or stop a live stream. While live, the screen shows the camera's charge, free space and the length of a recording on the camera, if the camera reports them. An icon on the camera card marks a stream. For a stream started by another app it appears only while **Remote** is connected. Files and GPS sync share the Bluetooth link. If the receiver disconnects, check the camera even after a Stop acknowledgement: it may reconnect. **Send Stop without starting a stream** retries Stop without sending credentials or starting video.

**Files** asks the camera to set its clock and time zone from the phone on connection and about once a minute while browsing over Wi-Fi. After pairing an **Action 6** in Files, **Remote** also requests a clock update over Bluetooth when starting a new session, without joining Wi-Fi. It skips quick reconnects within a minute of a confirmed update and never interrupts active control or GPS to refresh the clock. The camera card shows when the camera last confirmed the time, and warns when it did not answer and has not confirmed it for a day. USB export does not set the clock.

Tap the connection status of a saved camera and turn on **Auto-connect** to connect at launch or when it appears. **Open Remote at launch** goes straight to the controls of one camera. Back returns to **My cameras** and stays there. A magnet and a rocket on the connection status mark these two options. **My cameras** checks periodically. An open, disconnected **Remote** continuously listens for just that camera while the app is in the foreground. It starts connecting on detection. A camera switched off with its button reconnects when you switch it on again. With **Auto-connect** on, this also works with the phone locked or another app open, and after an update without opening the app. **App settings → Look for the camera after a phone restart** does the same after a restart and is off by default. **App settings → Permissions** shows what the phone allows and opens the place to allow the rest, including the battery and, on Xiaomi, Autostart. **My cameras** asks to check them while a permission is missing. Until you open it once, such a connection sends no location: Android does not allow it, and the notification says so. A notification shows that the app is looking, and **Stop searching** ends it. To tell a switched-off camera from a working one, the app briefly connects to it again and again, with a pause of a few seconds, and of 15 seconds after 3 hours without a connection. This uses charge of both devices. Open the app once after updating it or restarting the phone. Disconnect or Stop keeps the preference but waits for three consecutive scan windows without the camera before reconnecting on its return. Tap **Retry connection** to connect manually or Back to leave Remote.

The app's notification runs a timer while the camera records. **App settings → Recording timer for a watch** also sends it again every 10 seconds or at your own interval, in addition to **Recording vibration**, so an app that passes notifications on to a watch can signal each one.

During recording, Remote shows the coordinates sent over Bluetooth, horizontal accuracy in metres and the age of the location fix. Distance is measured in a straight line from the first position sent during this clip. Joining mid-clip leaves distance unknown. A dash means data is unavailable. A successful Bluetooth write does not confirm the camera saved the position in the video.

On **My cameras** and **Remote**, tap the connection status to see how long the camera has been connected, disconnect it, or look through remote connections over the last minute, five minutes, hour, day or week. Each entry shows the full session; the total includes only time inside the selected period. History starts with the first confirmed connection after the update. If the app exits unexpectedly, the last checkpoint marks the end of the recorded interval.

Opening the gallery does not copy anything to your phone. Select photos or videos and tap **Download**. **Cancel** stops the queue and automatic retries. Finished files stay on the phone. Tap **Download** again to resume unfinished whole files. Trimmed clips restart from the beginning.

New downloads go to `Movies/Open Action`, `Pictures/Open Action` or `Download/Open Action`. Older downloads remain in their original folders and are still recognized.

To prepare up to 200 selected files, tap **Prepare full originals** in the gallery. Once the originals have downloaded, choose the destination folder. Save the current file, cut a video, or save all remaining files without cuts. **Video tools** also offers a folder for a local MP4. The camera is only needed until downloads finish.

When you choose a folder, each MP4 gets the first live GPS position in its own interval, even if GPS only starts later. Without reception it gets the last position the camera knew, which can be far from the real place. Missing positions, unsupported metadata and existing geotags leave the file without a new tag. The summary lists these files separately from unreadable inputs skipped in a batch. Other apps with access to the folder can read or back up locations. Original files are not removed.

To move recordings from an Action 6 in one run, tap **Files** on its card in **My cameras**, choose **Export from camera** and create a scenario. It holds how full the phone may get, the output folder, GPS location, the largest part of a long video and whether to delete files from the camera. Tap **Start Wi-Fi** or **Start USB**. Before copying, the app lists all recordings on the camera, shows under each whether it was exported, and picks the oldest new ones that fit. Show all, new or exported files, then use **Select all** or **Clear all** for the files shown. An exported file can be exported again as a new copy. **History** on the export screen lists every run with its files, time and speed. During the run the export card in **My cameras** opens and shows the current speed, separate progress of the transfer and processing, how many files the camera has, and the state of every file. After the run it keeps only the result. If the camera starts recording during a Wi-Fi transfer, the app postpones the transfer and connects Remote to send GPS. Start the export again after the recording to continue. An interrupted run continues when you start the scenario again.

- **Wi-Fi**: the phone joins the camera's own network.
- **USB**: use a USB-C cable that carries data and select USB mode on the camera. Allow access to its `DCIM` folder once, and to `MISC/THM` if the scenario deletes files from the camera. In our test this was about twice as fast as Wi-Fi.

Files are saved to `Open Action` inside `Movies`, `Pictures` or `Download`, or to a folder you choose. **Add GPS location** and **Split long videos** are separate settings. **Estimate missing GPS** places a video or part without live GPS between the nearest known points before and after it, if they are no farther apart than the distance you set. The video's `com.apple.quicktime.location.note` field says that the place is estimated. The part size is exact, for example 3.95 GB, and no part is larger. A file that needs a location, splitting or your folder first waits in `Open Action/Inbox`. It is processed while the next file is copied. Its original is deleted from the phone after the finished files are checked. If this fails, the original stays there. **Delete from camera** is off by default. Burst photos and files saved with a DNG or WAV are never deleted over Wi-Fi.

**App settings** → **Updates** checks this repository's releases for a newer version when the app starts, and can download it by itself on networks without a data limit. Both can be turned off. The app offers to install a downloaded version at the next start; Android asks you to confirm. Copies installed from a store do not show these settings and make no such requests.

**App settings** → **Log** shows what the app has done since it started, updated live. The most recent 5,000 lines are kept in memory, so it works even with **Save logs** off. When you turn **Save logs** on, choose a folder once: from then on the app writes there by itself, one file per day, and never deletes anything in it. A line every minute shows that it is still writing. Without a folder it writes to its own folder.

**App settings** → **Send error reports** is off by default. When on, the app sends crashes and a fixed list of events to the developer through [Sentry](https://sentry.io), stored in the USA for 30 days: camera found, connected, silent or disconnected, recording started and ended, reminders sent, and why Android ended the app. They carry times, counts, reasons, the app and Android versions and the phone model. File and camera names, addresses, locations, passwords and the text of exceptions are never sent. One phone sends the same problem at most once a day, and at most 10 problems a day. Without internet, reports wait on the phone. Turning it off deletes those not sent yet.

Use **Video tools** in **My cameras** to pick a tool and then a local MP4. Trim one interval, split it at the next video keyframe into two audio/video files, or save a copy with a visible location from a synchronized Action 6 GPS track. Trim expands to surrounding keyframes; leave the end blank to keep the rest. Trimmed and split files omit camera telemetry. Copies go to `Movies/Open Action`; originals are unchanged. Other apps with access to that folder can read or back up the location.

## Build and test

Install JDK 21 and Android SDK packages `platforms;android-36` and `build-tools;35.0.0`.
Set `ANDROID_HOME` to the Android SDK directory, then run:

```sh
bash tools/build-debug.sh
```

This runs JVM tests and lint, then produces the debug-signed APK at
`app/build/outputs/apk/debug/app-debug.apk`. The Gradle wrapper verifies
the distribution checksum. GitHub Actions runs the same command, verifies the
APK signature and application ID and retains the APK, its SHA-256 and source commit
in a separate archive for each pushed commit. Check `COMMIT` against your revision and run
`sha256sum -c SHA256SUMS` inside the extracted archive. A failed revision does not cancel
its siblings. Reused builds link to the original run. No release credentials are used.

To publish a version that installed copies can find, raise `versionCode` and `versionName` in `app/build.gradle`, then push an annotated tag such as `v0.3.0`. The first line of its message is a title, the rest becomes the release notes shown in the app. The release workflow needs the repository secrets `RELEASE_KEYSTORE_BASE64` (a PKCS12 key store with the `open-action` key) and `RELEASE_KEYSTORE_PASSWORD`. Keep a copy of the key: without it, no copy signed with it can be updated. Tags with a suffix, such as `v0.3.0-rc.1`, are published as previews and are not offered in the app.

See [the camera remote parity plan](EASY-ACTION-PARITY.md),
[upstream documentation](OSMOSIS-UPSTREAM.md), and [MIT license](LICENSE.txt).
