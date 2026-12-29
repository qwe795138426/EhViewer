#!/usr/bin/env bash
# Run only on a trusted local machine, after independent review of the downloaded artifact.
set -euo pipefail
if [[ $# != 5 ]]; then
  echo 'Usage: sign-cloud-local.sh CLOUD_OUTPUT NEW_OUTPUT_DIR KEYSTORE_FILE PASSWORD_FILE TRUSTED_COMMIT_SHA' >&2
  exit 2
fi
source_dir=$(realpath "$1")
output_dir=$2
keystore=$(realpath "$3")
password_file=$(realpath "$4")
: "${ANDROID_HOME:?Set ANDROID_HOME to the trusted Android SDK}"
tools="$ANDROID_HOME/build-tools/37.0.0"
test -x "$tools/apksigner" && test -x "$tools/zipalign"
test -f "$keystore" && test -f "$password_file"
python3 "$(dirname "$0")/verify-cloud-output.py" "$source_dir" "$5"
expected=2b873225555401aa25e183503971ba0c6c09a0ae59b142580642e0fe421c4a25
mkdir "$output_dir"
for abi in arm64-v8a armeabi-v7a x86_64 universal; do
  input="$source_dir/zhviewer-${abi}-unsigned-aligned.apk"
  output="$output_dir/zhviewer-${abi}-signed.apk"
  test -f "$input"
  python3 "$(dirname "$0")/verify-apk-properties.py" "$input" "$abi" "$tools" > "$output_dir/${abi}-unsigned-badging.txt"
  "$tools/apksigner" sign --ks "$keystore" --ks-key-alias zhviewer \
    --ks-pass "file:$password_file" --key-pass "file:$password_file" \
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
    --v4-signing-enabled false --out "$output" "$input"
  "$tools/apksigner" verify --verbose --print-certs "$output" > "$output_dir/${abi}-verification.txt"
  grep -F "certificate SHA-256 digest: $expected" "$output_dir/${abi}-verification.txt" >/dev/null
  for scheme in 1 2 3; do grep -E "Verified using v${scheme} scheme .*: true" "$output_dir/${abi}-verification.txt" >/dev/null; done
  "$tools/zipalign" -c -P 16 4 "$output"
done
cp "$source_dir/mapping.txt" "$output_dir/mapping.txt"
cp "$source_dir/COMMIT" "$output_dir/COMMIT"
(cd "$output_dir" && sha256sum ./* > SHA256SUMS)
echo 'Local signatures verified; inspect the artifacts before distribution.'
