# Design

## Context

Facts below were verified against the tree this change was planned on (paths relative to `app/src/main/res/` unless stated).

- `values/strings.xml:238-246,249,250` carry `tools:ignore="MissingTranslation"` on eleven strings; `xmlns:tools` on the root (`values/strings.xml:1`) exists only for them (no other `tools:` attribute exists in any resource file; checked by scanning all `values*/*.xml`).
- There is no `lint.xml`, no lint baseline, and no `lint {}` block in `app/build.gradle`, so lint runs with defaults: `MissingTranslation` is already an error and lint aborts on errors. The suppressions are the only reason the build passes.
- A scan of every `values*/*.xml` (strings, string-arrays, plurals) against the default locale found no stray translations (no `ExtraTranslation` candidates) and no placeholder mismatches in existing translations. Five default resources are `translatable="false"` and exempt: `app_name`, `remote_status`, `dashboard_unavailable`, `dashboard_percent`, `battery_history_percent`.
- Russian lives in different files than the other locales: `values-ru/additional_ui.xml`, `remote_ui.xml`, `quick_guide.xml`, `experimental_wake.xml` (no `strings.xml`). The eleven dashboard strings already exist in Russian at `values-ru/remote_ui.xml:3-12` (plus `dashboard_reconnecting`), so Russian is only missing `month_abbreviations`.
- `month_abbreviations` is a string-array read by `MediaGridAdapter` (`ui/MediaGridAdapter.kt:44-45`) to build `date_header` ("30 JUL 2026") headers. de, es, uk and zh-rCN define it in their `strings.xml` (line 129-ish); `values-ru` does not, so Russian users get the English `JAN…DEC`. Whether lint's `MissingTranslation` covers arrays is not relied on here; the unit test covers arrays explicitly.
- Locales supported: `xml/locales_config.xml` lists en, de, es, ru, uk, zh-CN, matching the resource folders.

### Missing keys per locale

Default (`values/strings.xml`) has 303 named resources, of which 298 are translatable. Per locale, translatable keys with no translation:

| Locale | Missing | Keys |
|---|---|---|
| de | 11 | `dashboard_scan`, `dashboard_saved`, `dashboard_nearby`, `dashboard_unsupported`, `dashboard_disconnect_first`, `dashboard_no_camera`, `dashboard_ready`, `dashboard_camera_battery`, `dashboard_phone_battery`, `dashboard_photo`, `dashboard_reconnecting` |
| es | 11 | same eleven |
| uk | 11 | same eleven |
| zh-rCN | 11 | same eleven |
| ru | 1 | `month_abbreviations` (string-array, 12 items) |

The eleven are exactly the suppressed ones (`values/strings.xml:238-246,249,250`).

## Goals / Non-Goals

**Goals:**
- No English text shown to a user in a supported locale for any translatable resource.
- `MissingTranslation` can no longer be silenced by a suppression, and a regression fails a fast JVM test, not only the slower lint task.

**Non-Goals:**
- Rewording or retranslating any existing string; adding strings; plurals work; new locales; `fastlane/` metadata.
- Changing layout width/behavior: the new strings are of comparable length to existing ones (see Risks).

## Decisions

### D1. Translations (the exact values to add)

Terminology follows each locale's existing choices: German uses "Kamera"/"Akku"/informal "du" (cf. `remote_not_sent`), Spanish "cámara"/"batería"/informal imperative, Ukrainian "камера"/"заряд" with formal imperative (cf. `remote_not_sent`), Chinese "相机"/"电量" (cf. `rtmp_battery`). Ukrainian uses the typographic apostrophe ’ like the rest of the locale. Russian values are already present and are not changed.

| Key | de | es | uk | zh-rCN |
|---|---|---|---|---|
| `dashboard_scan` | Meine Kameras suchen | Buscar mis cámaras | Знайти мої камери | 查找我的相机 |
| `dashboard_saved` | Gespeicherte Kamera | Cámara guardada | Збережена камера | 已保存的相机 |
| `dashboard_nearby` | In der Nähe | Cerca | Поблизу | 附近 |
| `dashboard_unsupported` | Fernbedienung für diese Kamera nicht verfügbar | Control remoto no disponible para esta cámara | Пульт для цієї камери недоступний | 此相机暂不支持遥控 |
| `dashboard_disconnect_first` | Trenne die aktuelle Kamera, bevor du wechselst. | Desconecta la cámara actual antes de cambiar. | Від’єднайте поточну камеру перед перемиканням. | 切换前请先断开当前相机。 |
| `dashboard_no_camera` | Keine Kamera verbunden | Ninguna cámara conectada | Камеру не підключено | 未连接相机 |
| `dashboard_ready` | Kamera suchen oder auswählen | Busca o selecciona una cámara | Знайдіть або виберіть камеру | 查找或选择相机 |
| `dashboard_camera_battery` | Kamera-Akku | Batería de la cámara | Заряд камери | 相机电量 |
| `dashboard_phone_battery` | Telefon-Akku | Batería del teléfono | Заряд телефона | 手机电量 |
| `dashboard_photo` | Foto aufnehmen | Hacer una foto | Зробити фото | 拍照 |
| `dashboard_reconnecting` | Verbindung zur Kamera wird wiederhergestellt… | Reconectando con la cámara… | Повторне підключення до камери… | 正在重新连接相机… |

Russian `month_abbreviations` (new, in `values-ru/additional_ui.xml` right after `date_header`, which is at line 72): `ЯНВ, ФЕВ, МАР, АПР, МАЙ, ИЮН, ИЮЛ, АВГ, СЕН, ОКТ, НОЯ, ДЕК`, upper case like the other date-header words (`СЕГОДНЯ`, `ВЧЕРА`) and the other locales' arrays (the existing `date_header` format `%1$s %2$s %3$s` is already in Russian word order: day, month, year).

Placement: in de, es, uk and zh-rCN `strings.xml`, insert the eleven strings in the same order as the default file, directly after `remote_record_unknown` (de/es/uk line 235, zh-rCN line 237), i.e. before the locale's `dashboard_reconnect_enable`; in the default file the group sits at 238-250 between `remote_status` and `dashboard_group_start`. No new resource files.

Alternative considered: a separate `dashboard.xml` per locale like `highlight.xml`. Rejected: the strings already live in `strings.xml` in the default locale and the per-feature split exists for features added as units, not for an existing block.

### D2. Remove suppressions, then enforce

- Delete `tools:ignore="MissingTranslation"` from the eleven lines and the `xmlns:tools` attribute from `values/strings.xml:1`. Leave `translatable="false"` strings untouched.
- Add to `app/build.gradle` inside `android {}`: `lint { error 'MissingTranslation' }`. The severity is already error by default; pinning it makes a future `lint.xml`/baseline from downgrading it a visible build-file diff. Do not add `abortOnError false` or a baseline.

Alternative: rely on the default and add no `lint {}` block. Rejected because the stated acceptance is that completeness is an *enforced* check; one line makes the intent explicit and reviewable.

### D3. JVM resource-completeness test

`app/src/test/java/dev/konraditurbe/osmosis/core/StringResourcesTest.kt` (JUnit 4, `javax.xml.parsers`, no Android classes). Gradle runs unit tests with the module directory (`app/`) as working directory, so the test resolves `src/main/res` relative to it. It:

1. Parses every `values/*.xml` and collects `string`, `string-array`, `plurals` names, skipping `translatable="false"`.
2. For each locale folder `values-de|-es|-ru|-uk|-zh-rCN`, parses all its `*.xml` and asserts every collected name exists, listing missing keys as `locale: key`.
3. For `string` pairs, asserts the sorted multiset of `%N$x` placeholders matches; for arrays asserts equal item counts.
4. Asserts no file under any `values*/` contains `MissingTranslation` in a `tools:ignore`.
5. Discovers locale folders from disk instead of trusting the hardcoded five: list `values-*` directories, keep only those whose qualifier is a language (`xx`) or language+region (`xx-rYY`) and drop other qualifiers (today only `values-night`), then convert each qualifier to a BCP 47 tag (`zh-rCN` → `zh-CN`; plain `de` stays `de`). Assert that this set equals the `android:name` values of `<locale>` entries in `xml/locales_config.xml` minus `en`. Literal folder-name equality would fail on the current tree (`zh-rCN` vs `zh-CN`) and a check against the hardcoded list alone could not catch a stale folder or a config entry without a folder. Steps 2-3 then run over the discovered set.

Why a test as well as lint: the test is seconds, runs in `:app:testDebugUnitTest` before lint, covers arrays and placeholders deterministically, and its failure message names keys per locale. Not a tautology: it fails on the plausible regression of a new string added without all five translations or a copied suppression.

### D4. Process for the implementer

Translation values in D1 are final text for the implementer; do not machine-retranslate. Run `:app:lintDebug` once on the unmodified tree to record whether lint currently flags the Russian array (information only), then apply the change.

## Risks / Trade-offs

- [Longer German/Ukrainian text in compact dashboard widgets] → `dashboard_scan` and the tile titles are the tightest; the new strings are short phrases of similar length to existing translated labels (e.g. `dashboard_group_unavailable`); [INFERENCE] they fit, so check on device in the manual list rather than shortening speculatively.
- [Translation quality of machine-assisted text] → terminology is aligned with existing strings in each locale (D1 intro); native-speaker review can follow without code change since only text values are involved.
- [Textual merge conflicts in `values/strings.xml` and locale `strings.xml` with sibling changes that also add strings] → sibling changes add new files (`remote_unavailable.xml`, `saved_camera_range.xml`) or their own keys; this change only edits lines 1 and 238-250 of the default file and inserts one block per locale, so conflicts are trivially resolvable.
- [Another change rewords a `dashboard_*` string in D1] → that change must update the five translations itself (project rule); the unit test only checks presence, not meaning.
- [Lint pin is redundant today] → accepted, one line, intentional.

## Dependencies

Touches no Kotlin production code: not `MainActivity.kt`, not `CameraSession.kt`, so it is independent of `split-main-activity` and `split-camera-session` and can be applied in any order relative to them. Touches `values/strings.xml`, the five locale string files, `app/build.gradle` (lint block) and adds one test. The `explain-remote-unavailable-controls`, `clarify-download-failures`, `improve-action6-import-feedback` and `explain-out-of-range-saved-cameras` changes add strings with their own translations; they should be applied after this one or rebased over it so their completeness is checked by the new test from the start.

## Open Questions

- Native-speaker review of the new German, Spanish, Ukrainian and Chinese wording; wording changes would not affect specs or tasks.
