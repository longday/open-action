# Osmosis: Action 6 JPEG import prototype

Base: KonradIT/osmosis (MIT), commit 0de3bfc763360c8d03ad202e32fc66f85f108ec5.

1. Enable **Import Action 6 JPGs automatically on Offload** once.
2. Offload from a DJI Action 6 in Osmosis. Once the camera's first manifest snapshot arrives, the app imports JPEGs into shared storage `Pictures/Action6`. Camera originals are never deleted or modified.
3. In Google Photos, enable backup for the **Action6** device folder after the first photo appears. Photos are uploaded by Google Photos when the phone has internet; Osmosis never receives Google credentials. Camera Wi-Fi itself may not have internet. Use the desired backup quality and mobile-data settings in Photos.
4. Offload again with the same card; already imported items should be reported as skipped. Take a new JPG and Offload again; the new JPG should appear. Test both storage types, reconnection, download interruption, EXIF retention and Google Photos backup on real hardware before relying on it.

Prototype scope: no Bluetooth background discovery, no guarantee of connecting with screen locked, no simultaneous Osmosis GPS mode, no automatic expansion of historical pages or burst groups, no RAW/video, and no camera-triggered upload while shooting. This is not a production APK.

## Applying and building
```sh
git clone https://github.com/KonradIT/osmosis.git
cd osmosis
git checkout 0de3bfc763360c8d03ad202e32fc66f85f108ec5
git apply --check /path/to/action6-auto-import.patch
git apply /path/to/action6-auto-import.patch
bash ./gradlew testDebugUnitTest assembleDebug
```

Use JDK 21 and Android SDK 36. Test with a non-critical card and a photo that was not previously on the phone. Android may require Wi-Fi join approval, and the app currently uses its ordinary foreground Offload path. Reopen Offload after a failed or interrupted copy; this prototype does not retry in the background. Open Action uses a separate app ID and can coexist with a standard Osmosis install.

Cloud build attempt: the Gradle wrapper could not access the Gradle distribution host. No APK or hardware test.
