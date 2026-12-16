#!/usr/bin/env bash
# Creates the persistent Engawa signing key ON YOUR OWN COMPUTER (needs a JDK for keytool, and base64).
#   bash new-signing-key.sh [output directory outside any Git checkout]
# Writes:
#   engawa-release.p12           the key (PKCS12). Keep it and the password offline, in two places.
#   engawa-release.password      the password (random, 48 hex characters)
#   engawa-release.p12.base64    the value for the secret ENGAWA_KEYSTORE_B64
#   engawa-release.cert.sha256   the public certificate fingerprint, for engawa/ci/release-signing-cert.sha256
# Losing the key or the password means no later version can update an installed Engawa again.
# Never commit or upload the first three files anywhere except the repository secrets.
set -euo pipefail
dir=${1:-"$HOME/engawa-signing"}
mkdir -p "$dir"
chmod 700 "$dir"
if git -C "$dir" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  echo "Refusing: $dir is inside a Git working tree" >&2; exit 1
fi
[[ ! -e "$dir/engawa-release.p12" ]] || { echo "Refusing: $dir/engawa-release.p12 already exists" >&2; exit 1; }
umask 077
password=$(od -An -tx1 -N24 /dev/urandom | tr -d ' \n')
printf '%s' "$password" > "$dir/engawa-release.password"
keytool -genkeypair -storetype PKCS12 -keystore "$dir/engawa-release.p12" -alias engawa \
  -storepass:file "$dir/engawa-release.password" -keyalg RSA -keysize 4096 -validity 36500 \
  -dname "CN=Engawa Android" >/dev/null
base64 < "$dir/engawa-release.p12" | tr -d '\n' > "$dir/engawa-release.p12.base64"
keytool -list -v -keystore "$dir/engawa-release.p12" -storepass:file "$dir/engawa-release.password" -alias engawa \
  | sed -n 's/^[[:space:]]*SHA256: //p' | tr -d ':' | tr 'A-F' 'a-f' > "$dir/engawa-release.cert.sha256"
umask 022
chmod 644 "$dir/engawa-release.cert.sha256"
cat <<EOF
Created in $dir

GitHub: Settings > Secrets and variables > Actions > New repository secret
  ENGAWA_KEYSTORE_B64       = contents of engawa-release.p12.base64
  ENGAWA_KEYSTORE_PASSWORD  = contents of engawa-release.password
Certificate SHA-256 (public, safe to share): $(cat "$dir/engawa-release.cert.sha256")

Back up engawa-release.p12 and engawa-release.password offline (for example an encrypted USB drive and a
password manager). After registering the secrets you may delete engawa-release.p12.base64.
EOF
