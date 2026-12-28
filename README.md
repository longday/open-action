# Open Action

**[Download the debug APK (f7e62ef, ZIP)](https://github.com/longday/open-action/actions/runs/52279518796/artifacts/18043966389)** · [Latest successful builds on main](https://github.com/longday/open-action/actions/workflows/test.yml?query=branch%3Amain+event%3Apush+is%3Asuccess)

Sign in to GitHub to download. For a newer build, open the latest run and select **open-action-debug** under **Artifacts**.

Open-source Android controller and media browser for DJI cameras; the initial version supports Osmo Action 6 only. Open Action is inspired by [Osmosis by Konrad Iturbe and contributors](https://github.com/KonradIT/osmosis) (MIT, starting point [0de3bfc](https://github.com/KonradIT/osmosis/commit/0de3bfc763360c8d03ad202e32fc66f85f108ec5)) and Easy Action. It is not affiliated with DJI. No Easy Action APK or proprietary source is included.

## Current prototype

In **My cameras**, use **Add** if your camera isn't listed. Tap **Files** on its card, confirm pairing if prompted and join the camera's Wi-Fi network. If a remote session is active, disconnect it explicitly first; Back leaves it running.

The **Files** checklist shows elapsed seconds for each step and the total, alongside the previous and average times for this camera. Two bars sit below the table. The upper bar estimates progress for the current step and resets when the step changes. The lower bar tracks the whole connection, weighting steps by their average durations. Without history the upper bar pulses and the lower bar counts completed steps. A dash means no measurement yet. Only successful connections update history. Removing a saved camera clears its timings.

On supported cameras, tap **Stream** below **Files**. Create a named profile with the RTMP URL, Wi-Fi network and optional password, or select an existing profile. Your previous destination becomes the first profile. You can create, edit or delete profiles offline. The editor shows the full URL, including any stream key. Only the password is masked.

Disconnect **Remote**, choose video settings and tap **Start stream**. The checklist shows elapsed time for each step. A Start acknowledgement means the camera accepted the command, not that the receiver got video. Back leaves the stream running. Reopen **Stream** or tap its status to cancel setup or stop a live stream. Files and GPS sync share the Bluetooth link. If the receiver disconnects, check the camera even after a Stop acknowledgement: it may reconnect. **Send Stop without starting a stream** retries Stop without sending credentials or starting video.

**Files** asks the camera to set its clock and time zone from the phone on connection and about once a minute while browsing over Wi-Fi. After pairing an **Action 6** in Files, **Remote** also requests a clock update over Bluetooth when starting a new session, without joining Wi-Fi. It skips quick reconnects within a minute of a confirmed update and never interrupts active control or GPS to refresh the clock.

Enable **Connect automatically** in a saved camera’s menu to connect at launch or when it appears. **My cameras** checks periodically. An open, disconnected **Remote** continuously listens for just that camera while the app is in the foreground. It starts connecting on detection. Disconnect or Stop keeps the preference but waits for three consecutive scan windows without the camera before reconnecting on its return. Tap **Retry connection** to connect manually or Back to leave Remote.

During recording, Remote shows the coordinates sent over Bluetooth, horizontal accuracy in metres and the age of the location fix. Distance is measured in a straight line from the first position sent during this clip. Joining mid-clip leaves distance unknown. A dash means data is unavailable. A successful Bluetooth write does not confirm the camera saved the position in the video.

On **My cameras** and **Remote**, the status timer shows how long the camera has been in its current connection state. Tap the chart beside it to see remote connections over the last minute, five minutes, hour, day or week. Each entry shows the full session; the total includes only time inside the selected period. History starts with the first confirmed connection after the update. If the app exits unexpectedly, the last checkpoint marks the end of the recorded interval.

Opening the gallery does not copy anything to your phone. Select photos or videos and tap **Download**. **Cancel** stops the queue and automatic retries. Finished files stay on the phone. Tap **Download** again to resume unfinished whole files. Trimmed clips restart from the beginning.

**Action 6** can also send a full MP4 to the phone over a shared Wi-Fi network, without DJI Mimo. Networks without internet access have not been tested yet. Connect the phone to the network and allow location access so the app can recognize its name. Open **Files**, long-press the video and tap **Receive over local Wi-Fi**. Choose a network of the same router for the camera and enter its password. The camera may not list the phone’s 5 GHz network; use the router’s 2.4 GHz one. After setup the app stops at **Camera is ready**: nothing is sent until you tap **Send**, and **Cancel** ends the setup without a transfer. Each dialog waits up to five minutes.

One video is sent at a time, always in full. Use only a trusted network: the phone opens a password-protected SMB folder until the transfer ends, but the traffic may not be encrypted. The network must allow its devices to reach each other. Remote and streaming are unavailable during the transfer. It continues if you leave the app; its notification stops it. An interrupted video starts from the beginning. Any NAS destination previously saved on the camera is replaced and then erased. Setup also turns off the camera’s automatic backup. Originals on the camera are unchanged.

New downloads go to `Movies/Open Action`, `Pictures/Open Action` or `Download/Open Action`. Older downloads remain in their original folders and are still recognized.

To prepare up to 200 selected files, tap **Prepare full originals** in the gallery. Once the originals have downloaded, choose the destination folder. Save the current file, cut a video, or save all remaining files without cuts. **Video tools** also offers a folder for a local MP4. The camera is only needed until downloads finish.

When you choose a folder, each MP4 gets the first verified GPS position in its own interval, even if GPS only starts later. Missing fixes, unsupported metadata and existing geotags leave the file without a new tag. The summary lists these files separately from unreadable inputs skipped in a batch. Other apps with access to the folder can read or back up locations. Original files are not removed.

Use **Video tools** in **My cameras** to select a local MP4. Trim one interval, split it at the next video keyframe into two audio/video files, or save a copy with a visible location from a synchronized Action 6 GPS track. Trim expands to surrounding keyframes; leave the end blank to keep the rest. Trimmed and split files omit camera telemetry. Copies go to `Movies/Open Action`; originals are unchanged. Other apps with access to that folder can read or back up the location.

## Build and test

Install JDK 21 and Android SDK packages `platforms;android-36` and `build-tools;35.0.0`.
Set `ANDROID_HOME` to the Android SDK directory, then run:

```sh
bash tools/build-debug.sh
```

This runs JVM tests and lint, then produces the debug-signed APK at
`app/build/outputs/apk/debug/app-debug.apk`. The Gradle 8.14.5 wrapper verifies
the distribution checksum. GitHub Actions runs the same command, verifies the
APK signature and application ID and retains the APK, its SHA-256 and source commit
as the `open-action-debug` artifact. It does not publish a release or use release credentials.

See [the camera remote parity plan](EASY-ACTION-PARITY.md),
[upstream documentation](OSMOSIS-UPSTREAM.md), and [MIT license](LICENSE.txt).
