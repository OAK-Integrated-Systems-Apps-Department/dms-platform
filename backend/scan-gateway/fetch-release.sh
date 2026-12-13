#!/usr/bin/env bash
# For whoever DEPLOYS dms-core (not for clients): downloads one gateway release from the private GitHub repository into
# the folder dms-core serves from (SCAN_GATEWAY_ARTIFACTS_DIR), using the deployer's own `gh` login. The credential stays
# on the deployment machine; DMS clients download only from DMS.
#
#   ./fetch-release.sh gateway-v1.4.0 /srv/dms/gateway-artifacts [owner/repo]
set -euo pipefail
tag="${1:?usage: fetch-release.sh <tag, e.g. gateway-v1.4.0> <folder> [owner/repo]}"
dest="${2:?usage: fetch-release.sh <tag> <folder> [owner/repo]}"
repo_args=()
[ -n "${3:-}" ] && repo_args=(--repo "$3")
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
gh release download "$tag" "${repo_args[@]}" --dir "$tmp" --pattern 'DMS-Gateway-*' --pattern 'gateway-manifest.json' --pattern 'SHA256SUMS'
( cd "$tmp" && sha256sum -c SHA256SUMS )
mkdir -p "$dest"
# the manifest goes in last: the DMS only offers files it lists, so a half-copied release is never offered
find "$tmp" -type f ! -name gateway-manifest.json -exec cp {} "$dest"/ \;
cp "$tmp/gateway-manifest.json" "$dest"/
echo "Gateway $tag is in $dest"
