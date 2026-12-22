#!/usr/bin/env bash
set -euo pipefail
afe=app/src/main/afe
xiph="${1:-$afe/vendor/speexdsp-1.2.1}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
cc -std=c99 -O2 -DFLOATING_POINT -DUSE_SMALLFT -DVAR_ARRAYS -DEXPORT= \
   -I"$afe" -I"$xiph/include" -I"$xiph/libspeexdsp" \
   "$afe/y700_afe.c" "$afe/y700_afe_test.c" \
   "$xiph"/libspeexdsp/{preprocess,filterbank,fftwrap,smallft,mdf}.c \
   -lm -o "$tmp/test-y700-afe"
"$tmp/test-y700-afe"
