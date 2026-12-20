## Why

Eleven dashboard strings in `values/strings.xml` carry `tools:ignore="MissingTranslation"`, and four of the five non-English locales (German, Spanish, Ukrainian, Simplified Chinese) have no translation for any of them, so those users see English on the main dashboard (scan button, saved/nearby headers, battery tiles, shutter, reconnect banner). The suppressions also blind lint: a string added later without translations would pass `:app:lintDebug` as long as it copied the pattern. Separately, Russian has no `month_abbreviations`, so Russian date headers in the media grid read `30 JUL 2026`.

## What Changes

- Translate the 11 suppressed `dashboard_*` strings into German, Spanish, Ukrainian and Simplified Chinese (Russian already has them in `values-ru/remote_ui.xml`).
- Add the missing Russian `month_abbreviations` array.
- Remove every `tools:ignore="MissingTranslation"` from `values/strings.xml` (and the now-unused `xmlns:tools` declaration).
- Make lint enforce completeness: pin `MissingTranslation` to error severity in the app's lint configuration, and add a JVM test that fails when any translatable default resource lacks a translation in a supported locale or when a `MissingTranslation` suppression reappears.
- Strings with `translatable="false"` (`app_name`, `remote_status`, `dashboard_unavailable`, `dashboard_percent`, `battery_history_percent`) stay as they are.

Non-goals: new languages, rewording any existing English or translated text, new strings, per-string pluralization work, changing `locales_config.xml`, screenshots/store metadata translation (`fastlane/`).

## Capabilities

### New Capabilities
- `localization`: every user-visible string resource exists in the default locale and in each supported locale (de, es, ru, uk, zh-rCN), completeness is enforced by lint and a unit test, and no translation check is suppressed.

### Modified Capabilities

## Impact

- `app/src/main/res/values/strings.xml`, `values-de|-es|-uk|-zh-rCN/strings.xml`, `values-ru/additional_ui.xml`.
- `app/build.gradle` (lint block).
- New test `app/src/test/java/dev/konraditurbe/osmosis/core/StringResourcesTest.kt`.
- No Kotlin production code, no camera protocol, no layout change. Other changes that add strings already translate their own (see their designs); this change only needs to be merged without textual conflicts in `strings.xml`.
