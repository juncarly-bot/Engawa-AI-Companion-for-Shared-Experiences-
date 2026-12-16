#!/usr/bin/env bash
# Packages the dev APK for download from GitHub Actions: APK, SHA-256, signing certificate and licence files.
#   bash ci/deliver-apk.sh <built apk> <output dir> debug    CI debug key of this run (changes every run)
#   bash ci/deliver-apk.sh <built apk> <output dir> release  persistent Engawa key from the repository secrets
# The release key arrives only through ENGAWA_KEYSTORE_B64 / ENGAWA_KEYSTORE_PASSWORD (optional ENGAWA_KEY_ALIAS),
# is written to a private temporary file for apksigner and removed afterwards. Nothing secret is printed.
# Run from engawa/.
set -euo pipefail
input=$1 out=$2 kind=$3
signer="$ANDROID_HOME/build-tools/35.0.0/apksigner"
version=$(sed -n "s/^ *versionName '\(.*\)'$/\1/p" app/build.gradle)
name="Engawa-${version}-${GITHUB_SHA:0:7}"
mkdir -p "$out"
report() { if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then printf '%s\n' "$@" >> "$GITHUB_STEP_SUMMARY"; fi; printf '%s\n' "$@"; }

if [[ "$kind" == release ]]; then
  if [[ -z "${ENGAWA_KEYSTORE_B64:-}" || -z "${ENGAWA_KEYSTORE_PASSWORD:-}" ]]; then
    echo "signed=false" >> "${GITHUB_OUTPUT:-/dev/null}"
    report "### 継続署名の APK" \
      "継続署名の鍵（Secrets の ENGAWA_KEYSTORE_B64 と ENGAWA_KEYSTORE_PASSWORD）が未登録のため作成していません。手順は engawa/SIGNING.md。"
    exit 0
  fi
  umask 077
  keystore=$(mktemp "${RUNNER_TEMP:-/tmp}/engawa-key.XXXXXX")
  trap 'rm -f "$keystore"' EXIT
  printf '%s' "$ENGAWA_KEYSTORE_B64" | base64 -d > "$keystore"
  "$signer" sign --ks "$keystore" --ks-key-alias "${ENGAWA_KEY_ALIAS:-engawa}" \
    --ks-pass env:ENGAWA_KEYSTORE_PASSWORD --key-pass env:ENGAWA_KEYSTORE_PASSWORD --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false --out "$out/$name.apk" "$input"
  rm -f "$keystore"
  umask 022
  chmod 644 "$out/$name.apk"
else
  name="$name-debug"
  cp "$input" "$out/$name.apk"
fi

certs=$("$signer" verify --print-certs "$out/$name.apk")
[[ $(grep -c '^Signer #[0-9]* certificate SHA-256 digest' <<<"$certs") == 1 ]] || { echo "::error::Expected exactly one signer"; exit 1; }
cert=$(sed -n 's/^Signer #1 certificate SHA-256 digest: //p' <<<"$certs")
dn=$(sed -n 's/^Signer #1 certificate DN: //p' <<<"$certs")
pin=$(grep -v '^#' ci/release-signing-cert.sha256 2>/dev/null | tr -d ' \n' || true)
pinned="（未固定）"
if [[ "$kind" == release && -n "$pin" ]]; then
  [[ "$cert" == "$pin" ]] || { echo "::error::The release key in the secrets is not the pinned Engawa key ($cert)"; exit 1; }
  pinned="ci/release-signing-cert.sha256 と一致"
fi

(cd "$out" && sha256sum "$name.apk" > "$name.apk.sha256")
sha=$(cut -d' ' -f1 "$out/$name.apk.sha256")
size=$(stat -c %s "$out/$name.apk")
printf 'certificate SHA-256: %s\ncertificate DN: %s\n' "$cert" "$dn" > "$out/SIGNING-CERT.txt"
cp ../ASSET_LICENSE.md THIRD_PARTY_NOTICES.md "$out/"
echo "name=$name" >> "${GITHUB_OUTPUT:-/dev/null}"
echo "signed=true" >> "${GITHUB_OUTPUT:-/dev/null}"

if [[ "$kind" == release ]]; then
  title="### 継続署名の APK（Artifact: $name）"
  note="Engawa の継続署名鍵。以後の同じ鍵の版へ上書き更新できます。証明書：$pinned"
else
  title="### デバッグ署名の APK（Artifact: $name）"
  note="この実行だけの一時デバッグ鍵。次の版へ上書き更新できません。"
fi
report "$title" "" "| 項目 | 値 |" "| --- | --- |" \
  "| ファイル | \`$name.apk\`（$size bytes） |" \
  "| APK の SHA-256 | \`$sha\` |" \
  "| 署名証明書の SHA-256 | \`$cert\` |" \
  "| 署名 | $note |" \
  "| コミット | \`${GITHUB_SHA:-unknown}\` |"
