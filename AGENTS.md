# Building and delivering Open Action

## Local verification

- As soon as an app change is ready, run `bash tools/build-debug.sh` on the host and check the changed behavior on an emulator. Leave checks that need the camera to the owner, with the locally built app.
- Test video processing on a real camera original, and compare the result with it: recording time, location, tracks, duration.
- Run builds, downloads and emulator starts in the background with their follow-up steps chained. Show their output as it appears, without `-q`. Continue with other queued work, and wait only when nothing else can move.

## Owner's phone

- Build the signed app here with `bash ./gradlew :app:assembleRelease` and install that same file at once. It needs `keystore.properties` in the repository root; without it the APK is unsigned. Debug builds cannot replace a release.
- Keep an existing `keystore.properties`. If you had to create one, make it readable only by the user and remove it even when the build fails.
- Install only while the app is idle: no recording, stream, transfer or video processing. Trimming runs without a service, so an empty service list alone does not prove it. Before installing, read which app is on screen and that no Open Action player or editor is open. A check that prints nothing or fails proves nothing: do not install.
- Use `adb -s <phone> install -r <apk>` and confirm the installed version. If the signature or version does not match, report it. Never uninstall, clear data, force-stop or downgrade: the app has no backup.

## Publication

- Release every new app version on GitHub without asking, as soon as it is checked, on the owner's phone and in `main`. Follow the steps in `README.md`. Pushing any `v*` tag publishes a release, previews included.
- GitHub Actions only publishes. Never wait for it to verify or deliver a build, and never hold other work for it. If it fails, fix it.
- The in-app updater needs both a newer `versionName` and a higher `versionCode` than the installed copy. A version already delivered locally is not offered again when it is published later.
