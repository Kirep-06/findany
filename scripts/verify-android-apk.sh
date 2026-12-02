#!/usr/bin/env bash
set -euo pipefail

variant=${1:?Expected debug or release}
if [[ "$variant" != debug && "$variant" != release ]]; then
  echo "ERROR: Expected debug or release."
  exit 1
fi
apk="app/build/outputs/apk/$variant/app-$variant.apk"
sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK location is missing}}
forbidden='(^|[^[:alnum:]_])(INTERNET|ACCESS_NETWORK_STATE)([^[:alnum:]_]|$)'

if [[ ! -f "$apk" ]]; then
  echo "ERROR: Expected APK does not exist: $apk"
  exit 1
fi

if ! aapt2=$(find "$sdk/build-tools" -mindepth 2 -maxdepth 2 -name aapt2 -type f | sort -V | tail -n 1); then
  echo "ERROR: Could not enumerate Android SDK build-tools."
  exit 1
fi
if [[ ! -x "$aapt2" ]]; then
  echo "ERROR: Android SDK build-tools aapt2 executable not found."
  exit 1
fi

if ! permissions=$("$aapt2" dump permissions "$apk"); then
  echo "ERROR: Could not inspect permissions in $apk"
  exit 1
fi
printf '%s\n' "$permissions"

echo "Checking source and merged manifests for forbidden permissions."
manifest_list=$(mktemp)
trap 'rm -f -- "$manifest_list"' EXIT
if [[ ! -f app/src/main/AndroidManifest.xml ]] ||
  ! find app/src -type f -name AndroidManifest.xml -print0 > "$manifest_list"; then
  echo "ERROR: Could not enumerate source manifests."
  exit 1
fi
mapfile -d '' -t source_manifests < "$manifest_list"
if ! find "app/build/intermediates/merged_manifest/$variant" -type f \
  -name AndroidManifest.xml -print0 > "$manifest_list"; then
  echo "ERROR: Could not enumerate $variant merged manifests."
  exit 1
fi
mapfile -d '' -t merged_manifests < "$manifest_list"
if (( ${#source_manifests[@]} == 0 || ${#merged_manifests[@]} == 0 )); then
  echo "ERROR: Expected source and $variant merged manifests."
  exit 1
fi

check_permissions() {
  local status=0
  grep "$@" || status=$?
  case "$status" in
    0) echo "ERROR: Forbidden network permission detected."; exit 1 ;;
    1) ;;
    *) echo "ERROR: Permission scan failed (grep exit $status)."; exit 1 ;;
  esac
}
check_permissions -nHE "$forbidden" "${source_manifests[@]}" "${merged_manifests[@]}"
check_permissions -E "$forbidden" <<< "$permissions"

if [[ "$variant" == release ]]; then
  size=$(stat -c '%s' "$apk")
  if (( size > 3500000 )); then
    echo "ERROR: Release APK is $size bytes (maximum 3500000)."
    exit 1
  fi
  "${aapt2%/*}/apksigner" verify "$apk"
  echo "Signed Release APK size: $size bytes"
fi
