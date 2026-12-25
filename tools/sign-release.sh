#!/bin/bash
# Signs an APK with the owner's private key so that it still installs over versions signed with the
# public debug key, and nothing signed with the public key installs over it (key rotation, Android 11+).
#
# usage: SSHPAL_KEYSTORE=key.p12 SSHPAL_KEYSTORE_PASSWORD=… [SSHPAL_KEY_ALIAS=vpsbuddy] tools/sign-release.sh in.apk out.apk
set -euo pipefail
in=$1; out=$2; here=$(cd "$(dirname "$0")/.." && pwd)
: "${SSHPAL_KEYSTORE:?path of the private key store}" "${SSHPAL_KEYSTORE_PASSWORD:?its password}"
export SSHPAL_KEYSTORE_PASSWORD
signer=$(command -v apksigner || ls "${ANDROID_HOME:?}"/build-tools/*/apksigner | sort -V | tail -n 1)
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
old=(--ks "$here/app/debug.p12" --ks-type PKCS12 --ks-key-alias androiddebugkey --ks-pass pass:android)
new=(--ks "$SSHPAL_KEYSTORE" --ks-key-alias "${SSHPAL_KEY_ALIAS:-vpsbuddy}" --ks-pass env:SSHPAL_KEYSTORE_PASSWORD)
"$signer" rotate --out "$work/lineage" --old-signer "${old[@]}" --new-signer "${new[@]}"
"$signer" sign --lineage "$work/lineage" --rotation-min-sdk-version 30 --min-sdk-version 30 --out "$out" "${old[@]}" --next-signer "${new[@]}" "$in"
rm -f "$out.idsig"
"$signer" verify --min-sdk-version 30 --print-certs "$out" | grep -i 'certificate SHA-256'
