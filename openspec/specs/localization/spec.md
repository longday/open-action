# localization Specification

## Purpose

Defines which locales the app supports and the guarantee that every user-visible string is available in each of them, with that guarantee enforced by automated checks instead of suppressions.

## Requirements

### Requirement: Complete translations in every supported locale
Every translatable string, string array and plurals resource defined in the default locale SHALL have a translation in each supported locale: German, Spanish, Russian, Ukrainian and Simplified Chinese. A user running the app in a supported locale MUST NOT see default-locale (English) text for any translatable resource, including the dashboard controls and the media date headers. Resources marked `translatable="false"` are exempt.

#### Scenario: Dashboard strings in German
- **WHEN** the device language is German and the dashboard is shown
- **THEN** the scan button, saved/nearby headers, battery tile titles, shutter label, "no camera" and "ready" status lines and the reconnecting banner are German

#### Scenario: Dashboard strings in Spanish, Ukrainian and Simplified Chinese
- **WHEN** the device language is Spanish, Ukrainian or Simplified Chinese
- **THEN** the same eleven dashboard strings resolve to that language's translation, not to English

#### Scenario: Russian date headers
- **WHEN** the device language is Russian and the media grid shows a date header
- **THEN** the month is a Russian abbreviation (for example ЯНВ for January) and not an English one

#### Scenario: Non-translatable resources stay untranslated
- **WHEN** a default-locale string is marked `translatable="false"`
- **THEN** it is not required in any locale and its absence is not reported

### Requirement: Translations preserve placeholders
A translated string SHALL contain exactly the same format placeholders (positions and conversion types) as its default-locale counterpart.

#### Scenario: Placeholder mismatch is detected
- **WHEN** a translation drops, adds or retypes a placeholder such as `%1$d` relative to the default string
- **THEN** the automated resource check fails and names the string and locale

### Requirement: Missing translations fail the build checks
The project's lint configuration SHALL treat `MissingTranslation` as an error, and the unit-test suite SHALL contain a check that fails when a translatable default resource lacks a translation in a supported locale. No resource file MAY suppress `MissingTranslation`.

#### Scenario: New string without translations
- **WHEN** a translatable string is added to the default locale and omitted from one supported locale
- **THEN** the unit-test check fails naming the string and the locale, and `:app:lintDebug` reports an error

#### Scenario: Suppression is not allowed
- **WHEN** any resource file contains `tools:ignore="MissingTranslation"`
- **THEN** the unit-test check fails naming the file

#### Scenario: Clean tree passes
- **WHEN** every translatable default resource has a translation in all five locales and no suppression exists
- **THEN** the unit-test check passes and lint reports no `MissingTranslation` issue
