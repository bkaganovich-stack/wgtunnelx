#!/usr/bin/env bash
# Prints the Xray-core release an AndroidLibXrayLite release is built from.
#   scripts/xray-core-version.sh [libxray-tag]     (default: xray/libxray.version)
# AndroidLibXrayLite tags don't always match Xray-core: it is sometimes rebuilt for its other
# dependencies (v26.11.26 is Xray-core v26.11.9 with a newer zstd). Its go.mod pins Xray-core by
# commit, so the Xray-core tag on that commit is the answer, e.g. "v26.11.9". When no tag points
# at the commit, prints "commit <sha> <Go module version>" and the caller builds Xray-core from source.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
LIB=${1:-$(tr -d '[:space:]' < "$ROOT/xray/libxray.version")}
XRAY_REPO=https://github.com/XTLS/Xray-core

gomod=$(curl -fsSL "https://raw.githubusercontent.com/2dust/AndroidLibXrayLite/$LIB/go.mod")
module=$(awk '$1 == "github.com/xtls/xray-core" { print $2; exit }' <<<"$gomod")
if [ -z "$module" ]; then
  echo "xray-core-version.sh: no github.com/xtls/xray-core in the go.mod of AndroidLibXrayLite $LIB" >&2
  exit 1
fi

tags=$(git ls-remote --tags "$XRAY_REPO")
# a pseudo-version (v1.260327.1-0.20261109052709-676eaf66f8f0) ends in a 12-character commit prefix;
# a plain module version is a tag of its own
if [[ $module =~ -([0-9a-f]{12})$ ]]; then
  sha=${BASH_REMATCH[1]}
else
  tag=$module
  # Xray-core publishes v26.2.2 as the Go module version v1.260202.0, not always as a tag
  if [[ $module =~ ^v1\.([0-9]{2})([0-9]{2})([0-9]{2})\.[0-9]+$ ]] &&
    ! grep -q "refs/tags/$module$" <<<"$tags"; then
    tag="v${BASH_REMATCH[1]}.$((10#${BASH_REMATCH[2]})).$((10#${BASH_REMATCH[3]}))"
  fi
  sha=$(awk -v t="refs/tags/$tag" '$2 == t || $2 == t "^{}" { s = $1 } END { print s }' <<<"$tags")
  sha=${sha:0:12}
fi
if [ -z "$sha" ]; then
  echo "xray-core-version.sh: Xray-core $module (from AndroidLibXrayLite $LIB) is not in $XRAY_REPO" >&2
  exit 1
fi

# release tags look like v26.11.9; the v1.x tags are Go module versions
release=$(awk -v s="$sha" 'index($1, s) == 1 { t = $2; sub("^refs/tags/", "", t); sub("\\^\\{\\}$", "", t); print t }' <<<"$tags" \
  | grep -E '^v[0-9]{2}\.[0-9]{1,2}\.[0-9]{1,2}$' | sort -V | tail -1 || true)
if [ -n "$release" ]; then
  echo "$release"
else
  echo "commit $sha $module"
fi
