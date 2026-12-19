#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$sdk" || ! -f "$sdk/platforms/android-36/android.jar" || ! -f "$sdk/build-tools/35.0.0/source.properties" ]]; then
  printf >&2 '%s\n' 'Set ANDROID_HOME and install SDK packages platforms;android-36 and build-tools;35.0.0.'
  exit 2
fi
export ANDROID_HOME="$sdk"
java_bin=java
if [[ -n "${JAVA_HOME:-}" ]]; then java_bin="$JAVA_HOME/bin/java"; fi
if ! "$java_bin" -version 2>&1 | grep -Eq 'version "21([.+"]|$)'; then
  printf >&2 '%s\n' 'Set JAVA_HOME to a JDK 21 installation.'
  exit 2
fi
bash ./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
