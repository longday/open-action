# Open Action

Open-source Android controller and photo importer for DJI cameras; the initial version supports Osmo Action 6 only. Open Action is inspired by [Osmosis by Konrad Iturbe and contributors](https://github.com/KonradIT/osmosis) (MIT, starting point [0de3bfc](https://github.com/KonradIT/osmosis/commit/0de3bfc763360c8d03ad202e32fc66f85f108ec5)) and Easy Action. It is not affiliated with DJI. No Easy Action APK or proprietary source is included.

## Current prototype

Automatic import is off by default. The current dashboard does not let you enable it or start Offload. When enabled, import starts only through Offload on the DJI Osmo Action 6 and copies only JPG/JPEG files from the first catalogue page to Android's shared `Pictures/Action6` folder. It skips previously imported photos and leaves camera originals untouched. Enable backup for that folder in Google Photos. Photos uploads when the phone has internet; Open Action does not receive Google credentials.

This automates copying **after** connection. It does not yet discover and connect to a nearby camera with the phone locked, enumerate all historical pages automatically, or guarantee concurrent GPS and Offload. A camera and phone are required for end-to-end verification.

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

See [the camera remote parity plan](EASY-ACTION-PARITY.md), [the Action 6 import guide and test plan](ACTION6-AUTO-IMPORT.md),
[upstream documentation](OSMOSIS-UPSTREAM.md), and [MIT license](LICENSE.txt).
