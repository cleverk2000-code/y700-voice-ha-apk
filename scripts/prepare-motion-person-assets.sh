#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
dest=app/src/main/assets/motion
mkdir -p "$dest"
tmp=$(mktemp)
trap 'rm -f "$tmp"' EXIT
download() { curl --fail --location --silent --show-error --retry 3 --connect-timeout 15 "$1" -o "$2"; }
download https://raw.githubusercontent.com/tensorflow/tflite-micro/aeac6f39e5c7475cea20c54e86d41e3a38312546/tensorflow/lite/micro/models/person_detect.tflite "$tmp"
printf '%s  %s\n' 808cfdfc0cf3a6fa6f6fa26bfa379ea97c16d5db7334637766e39c3408502e9d "$tmp" | sha256sum -c
python3 - "$tmp" "$dest/person-vww.tflite" <<'PY'
import hashlib
import sys
from pathlib import Path

# Old TFLM FlatBuffer sets quantized_dimension=3 on rank-1 int32
# convolution biases. LiteRT validates the axis; correct it to the only
# axis (0). This changes no weights, scores or quantization values.
data = bytearray(Path(sys.argv[1]).read_bytes())
for offset in (263264,261296,257664,254032,247328,243600,242656,241328,240000,237904,235808,232176,228544,224912):
    assert data[offset:offset+4] == b"\x03\x00\x00\x00"
    data[offset:offset+4] = bytes(4)
assert hashlib.sha256(data).hexdigest()=="77cac99d46416295fc3ec9cf752dec8e0c8aafd9421475da6c86439aee22e1c4"
Path(sys.argv[2]).write_bytes(data)
PY
download https://storage.googleapis.com/mediapipe-models/object_detector/efficientdet_lite0/int8/1/efficientdet_lite0.tflite "$tmp"
printf '%s  %s\n' 0720bf247bd76e6594ea28fa9c6f7c5242be774818997dbbeffc4da460c723bb "$tmp" | sha256sum -c
cp "$tmp" "$dest/preview-efficientdet.tflite"
