#!/usr/bin/env bash
# Puts the Xray-core command-line build that xray/libxray.version is made from into <dir>/xray,
# for checking generated configs with `xray run -test`, and prints its version.
#   scripts/fetch-xray.sh <dir> [libxray-tag]
# Downloads the Xray-core release (Linux x64 or macOS); for an untagged commit it builds Xray-core
# from source, which needs Go (GOTOOLCHAIN=auto fetches the Go version Xray-core asks for).
set -euo pipefail
DIR=${1:?output dir}
mkdir -p "$DIR"
version=$("$(dirname "$0")/xray-core-version.sh" ${2:+"$2"})

if [[ $version == v* ]]; then
  case "$(uname -s)-$(uname -m)" in
    Linux-x86_64) asset=Xray-linux-64.zip ;;
    Linux-aarch64) asset=Xray-linux-arm64-v8a.zip ;;
    Darwin-arm64) asset=Xray-macos-arm64-v8a.zip ;;
    Darwin-x86_64) asset=Xray-macos-64.zip ;;
    *) echo "fetch-xray.sh: no Xray-core build for $(uname -sm)" >&2; exit 1 ;;
  esac
  curl -fsSL -o "$DIR/xray.zip" "https://github.com/XTLS/Xray-core/releases/download/$version/$asset"
  unzip -q -o "$DIR/xray.zip" xray -d "$DIR"
  rm "$DIR/xray.zip"
else
  # "commit <sha> <module version>": build that module version, fetched through the Go proxy
  read -r _ sha module <<<"$version"
  GOBIN="$(cd "$DIR" && pwd)" CGO_ENABLED=0 GOTOOLCHAIN=auto \
    go install -trimpath "github.com/xtls/xray-core/main@$module"
  mv "$DIR/main" "$DIR/xray"
  version="commit $sha"
fi
chmod +x "$DIR/xray"
echo "$version"
