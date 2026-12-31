# Tasks

## 1. Completeness test first

- [x] 1.1 Add `app/src/test/java/io/longday/openaction/core/StringResourcesTest.kt` per design D3 (missing keys per locale incl. arrays/plurals, placeholder parity, array item counts, no `MissingTranslation` suppression, locale folders discovered from disk (excluding `values-night`, `zh-rCN` mapped to `zh-CN`) equal `xml/locales_config.xml` minus `en`). Verify `./gradlew :app:testDebugUnitTest --tests '*StringResourcesTest'` fails and reports exactly the 11 dashboard keys for de/es/uk/zh-rCN, `month_abbreviations` for ru, and the 11 suppressions.

## 2. Translations

- [x] 2.1 Insert the eleven `dashboard_*` strings from design D1 into `values-de/strings.xml` and `values-es/strings.xml` after `remote_record_unknown`, in default-file order. Verify by inspection that each key appears once and the test reports no missing key for de and es.
- [x] 2.2 Same for `values-uk/strings.xml` and `values-zh-rCN/strings.xml`. Verify the test reports no missing key for uk and zh-rCN.
- [x] 2.3 Add `month_abbreviations` (12 items, design D1) to `values-ru/additional_ui.xml` after `date_header`. Verify the test reports no missing key for ru and the array has 12 items.

## 3. Remove suppressions and pin lint

- [x] 3.1 Remove `tools:ignore="MissingTranslation"` from the eleven lines in `values/strings.xml` and drop the unused `xmlns:tools` attribute. Verify with `grep -rn 'MissingTranslation' app/src/main/res/values*` returning nothing and the suppression assertion in the test passing. Keep unrelated `tools:targetApi` in `themes.xml`.
- [x] 3.2 Add `lint { error 'MissingTranslation' }` inside `android {}` in `app/build.gradle`. Verify `bash tools/build-debug.sh` (tests, `:app:lintDebug`, `:app:assembleDebug`) passes with no `MissingTranslation` finding and no baseline or `abortOnError false` added.
- [x] 3.3 Verify enforcement once: temporarily add an untranslated `<string name="zz_probe">x</string>` to `values/strings.xml`, confirm both the unit test and `:app:lintDebug` fail naming `zz_probe`, then remove it (do not commit the probe).

## Manual device checks

- [x] M.1 Run the CI APK with the device language set to German, Spanish, Ukrainian and Simplified Chinese; open the dashboard before scanning and confirm no English remains on it ("Find my cameras" button, battery tiles, "No camera connected"/"Find or select a camera" status) and that the translated scan button and tile titles are not clipped.
- [x] M.2 Set the device language to Russian and open a media grid; confirm date headers show a Russian month abbreviation.
- [x] M.3 Trigger a reconnect (turn the camera off and on while connected) and confirm the reconnecting banner and notification text are translated.
  - CI APK `1d230a7`, Android 37, Russian: switching off the virtual Action 6's Bluetooth radio during GPS writes showed “Повторное подключение…” on the dashboard, in More connection options and in the Android notification. Switching it back on allowed a new session after discovery.
