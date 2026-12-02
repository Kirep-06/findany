#!/usr/bin/env bash
set -euo pipefail

verify="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)/verify-android-apk.sh"
fixture=$(mktemp -d)
trap 'rm -rf -- "$fixture"' EXIT
cd "$fixture"

export ANDROID_SDK_ROOT="$fixture/sdk"
export REAL_FIND
REAL_FIND=$(command -v find)
export REAL_GREP
REAL_GREP=$(command -v grep)
mkdir -p mock-bin sdk/build-tools/35.0.0 app/src/main app/build/outputs/apk/release \
  app/build/intermediates/merged_manifest/{debug,release}

cat > sdk/build-tools/35.0.0/aapt2 <<'MOCK'
#!/usr/bin/env bash
printf '%s\n' "${APK_PERMISSIONS:-package: com.findany.app}"
MOCK
cat > sdk/build-tools/35.0.0/apksigner <<'MOCK'
#!/usr/bin/env bash
[[ "$1" == verify && -f "$2" ]]
MOCK
cat > mock-bin/find <<'MOCK'
#!/usr/bin/env bash
"$REAL_FIND" "$@" || exit $?
if [[ "$1" == app/src && "${FAIL_FIND:-0}" == 1 ]]; then exit 2; fi
MOCK
cat > mock-bin/grep <<'MOCK'
#!/usr/bin/env bash
if [[ "$1" == "${FAIL_GREP:-}" ]]; then exit 2; fi
exec "$REAL_GREP" "$@"
MOCK
chmod +x mock-bin/* sdk/build-tools/35.0.0/{aapt2,apksigner}
export PATH="$fixture/mock-bin:$PATH"

expect_failure() {
  local expected=$1 output
  shift
  if output=$("$@" 2>&1) || [[ "$output" != *"$expected"* ]]; then
    printf 'Expected failure containing %s\n%s\n' "$expected" "$output" >&2
    exit 1
  fi
}

apk=app/build/outputs/apk/release/app-release.apk
merged=app/build/intermediates/merged_manifest/release/AndroidManifest.xml
source_manifest=app/src/main/AndroidManifest.xml
truncate -s 3500000 "$apk"
printf '<manifest/>\n' > "$source_manifest"
cp "$source_manifest" app/build/intermediates/merged_manifest/debug/AndroidManifest.xml
expect_failure 'Expected source and release merged manifests' bash "$verify" release
cp "$source_manifest" "$merged"
bash "$verify" release

expect_failure 'Could not enumerate source manifests' env FAIL_FIND=1 bash "$verify" release
expect_failure 'Permission scan failed (grep exit 2)' env FAIL_GREP=-nHE bash "$verify" release
expect_failure 'Permission scan failed (grep exit 2)' env FAIL_GREP=-E bash "$verify" release
expect_failure 'Forbidden network permission' env APK_PERMISSIONS=android.permission.INTERNET bash "$verify" release
printf 'android.permission.ACCESS_NETWORK_STATE\n' > "$merged"
expect_failure 'Forbidden network permission' bash "$verify" release
cp "$source_manifest" "$merged"
rm -- "$source_manifest"
expect_failure 'Could not enumerate source manifests' bash "$verify" release
cp "$merged" "$source_manifest"

truncate -s 3500001 "$apk"
expect_failure 'maximum 3500000' bash "$verify" release
