#!/usr/bin/env bash
# Usage: check-apk-version.sh <tag like v2.4.0> [apk]
# Fails unless app/build.gradle.kts and (if given) the built APK both say versionName = tag without "v".
# A release whose tag points at old code attaches an old APK (v2.4.0 shipped 2.3.0 this way).
set -euo pipefail
tag="$1"; apk="${2:-}"
want="${tag#v}"
src=$(sed -nE 's/^[[:space:]]*versionName = "([^"]+)".*/\1/p' app/build.gradle.kts | head -1)
if [ "$src" != "$want" ]; then
  echo "::error::Tag $tag but app/build.gradle.kts has versionName \"$src\". Bump versionName/versionCode, or tag the right commit."
  exit 1
fi
echo "Source versionName $src matches $tag"
if [ -n "$apk" ]; then
  aapt2=$(find "$ANDROID_HOME/build-tools" -name aapt2 -type f | sort -V | tail -1)
  got=$("$aapt2" dump badging "$apk" | sed -nE "s/.*versionName='([^']+)'.*/\1/p" | head -1)
  if [ "$got" != "$want" ]; then
    echo "::error::$apk has versionName \"$got\", expected \"$want\"."
    exit 1
  fi
  echo "APK $apk versionName $got matches $tag"
fi
