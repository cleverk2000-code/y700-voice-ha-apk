#!/usr/bin/env bash
set -euo pipefail
version=1.2.1
sha=8c777343e4a6399569c72abc38a95b24db56882c83dbdb6c6424a5f4aeb54d3d
dir=app/src/main/afe
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
tarball="$tmp/speexdsp-$version.tar.gz"
curl --proto '=https' --tlsv1.2 --fail --silent --show-error --location --retry 3 --connect-timeout 20 \
  "https://downloads.xiph.org/releases/speex/speexdsp-$version.tar.gz" -o "$tarball"
printf '%s  %s\n' "$sha" "$tarball" | sha256sum -c -
mkdir -p "$dir/vendor" app/src/main/assets/third_party
tar -xzf "$tarball" --no-same-owner --no-same-permissions -C "$dir/vendor"
cp "$dir/vendor/speexdsp-$version/COPYING" app/src/main/assets/third_party/SpeexDSP-COPYING.txt
entry=app/src/main/cpp/CMakeLists.txt
test -s "$entry"
line='include("${CMAKE_CURRENT_SOURCE_DIR}/../afe/y700-afe.cmake")'
grep -Fqx "$line" "$entry" || printf '\n%s\n' "$line" >> "$entry"
