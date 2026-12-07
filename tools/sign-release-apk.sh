#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"
: "${RUNNER_TEMP:?Expected GitHub Actions runner temp directory}"
: "${NOODLE_KEYSTORE_B64:?Missing Actions Secret NOODLE_KEYSTORE_BASE64 (or supported alias)}"
: "${NOODLE_STORE_PASSWORD:?Missing Actions Secret NOODLE_KEYSTORE_PASSWORD (or supported alias)}"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
: "${sdk:?Android SDK not available}"
bt="$sdk/build-tools/36.0.0"
umask 077
work="$(mktemp -d "$RUNNER_TEMP/noodle-sign.XXXXXX")"
trap 'rm -rf -- "$work"' EXIT
printf '%s' "$NOODLE_KEYSTORE_B64" | base64 --decode > "$work/release.keystore"
unset NOODLE_KEYSTORE_B64
test -s "$work/release.keystore"
export NOODLE_KEY_PASSWORD="${NOODLE_KEY_PASSWORD:-$NOODLE_STORE_PASSWORD}"
mapfile -t builds < <(find app/build/outputs/apk/release -type f -name '*-unsigned.apk')
[[ ${#builds[@]} -eq 1 ]] || { echo 'Expected exactly one unsigned ARM64 release APK.' >&2; exit 1; }
"$bt/zipalign" -P 16 -f 4 "${builds[0]}" "$work/aligned.apk"
args=(--ks "$work/release.keystore" --ks-pass env:NOODLE_STORE_PASSWORD --key-pass env:NOODLE_KEY_PASSWORD)
if [[ -n "${NOODLE_KEY_ALIAS:-}" ]]; then args+=(--ks-key-alias "$NOODLE_KEY_ALIAS"); fi
"$bt/apksigner" sign "${args[@]}" --out "$work/signed.apk" "$work/aligned.apk"
"$bt/apksigner" verify --verbose --print-certs "$work/signed.apk" > "$work/signature.txt"
mapfile -t certs < <(sed -nE 's/^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$/\1/p' "$work/signature.txt")
[[ ${#certs[@]} -eq 1 ]] || { echo 'Expected exactly one verified APK signer.' >&2; exit 1; }
if [[ "${certs[0],,}" == "50cb68235b38c809a5bfb22a1736d7d4b30279db08844672a0dbada3cee85368" ]]; then
    echo 'The configured Actions Secret contains the previously exposed signing key. Replace it. No APK uploaded.' >&2
    exit 1
fi
"$bt/zipalign" -c -P 16 4 "$work/signed.apk"
APK_BADGING_OUT="$work/APK_BADGING.txt" bash tools/verify-apk.sh "$work/signed.apk" "$bt/aapt2" >/dev/null
grep -Fx "native-code: 'arm64-v8a'" "$work/APK_BADGING.txt" >/dev/null
out=build-certification/signed-release
mkdir -p "$out"
cp "$work/signed.apk" "$out/NoodleMobile-v0.34.2-SNP-Studio-arm64.apk"
cp "$work/signature.txt" "$out/SIGNATURE.txt"
cp "$work/APK_BADGING.txt" "$out/APK_BADGING.txt"
(cd "$out"; sha256sum ./*.apk > SHA256.txt)
echo "Verified release signer SHA-256: ${certs[0]}"
