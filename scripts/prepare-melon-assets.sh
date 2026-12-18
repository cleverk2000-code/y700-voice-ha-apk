#!/usr/bin/env bash
# Reproduce the compact clean-ASR word lattice; model inputs are public and hash-pinned.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
OUT="$ROOT/app/src/main/assets/melon"
mkdir -p "$WORK/g2pk" "$OUT"
touch "$WORK/g2pk/__init__.py"
get() { curl --proto '=https' -fLsS --retry 3 "$1" -o "$2"; }
check() { test "$(git hash-object "$1")" = "$2"; }
G2PK=https://raw.githubusercontent.com/Kyubyong/g2pK/3bb9d5afc5159220d5d16492aca7a58f121b6073
CMU=https://raw.githubusercontent.com/cmusphinx/cmudict/74790861f652b15e4ac49015a90074ad62a27690
NIKL=https://raw.githubusercontent.com/muik/transliteration/55539265f4ba8eb4c008cdda74b62c8571b87c52/data/source/korean-go.txt
get "$G2PK/g2pk/english.py" "$WORK/g2pk/english.py"
get "$G2PK/g2pk/utils.py" "$WORK/g2pk/utils.py"
get "$G2PK/LICENSE" "$OUT/LICENSE-g2pK.txt"
get "$CMU/cmudict.dict" "$WORK/cmudict.dict"
get "$CMU/LICENSE" "$OUT/LICENSE-CMUdict.txt"
get "$NIKL" "$WORK/nikl-loanwords.txt"
check "$WORK/g2pk/english.py" 77762d95b0a3b65639a885cc43fb70b684266f44
check "$WORK/g2pk/utils.py" b91b347a5cc068a9456bf7b6293848d0675fdb30
check "$OUT/LICENSE-g2pK.txt" 261eeb9e9f8b2b4b0d119366dda99c6fd7d35c64
check "$WORK/cmudict.dict" 2c0411740cce3e2026a80b90b650d5f6a7258164
check "$WORK/nikl-loanwords.txt" f639796b76f49e82388880ebc4ce3539568b3a6d
python3 -m venv "$WORK/venv"
PY="$WORK/venv/bin/python"
"$PY" -m pip install --quiet --disable-pip-version-check jamo==0.4.1 wordfreq==3.1.1
PYTHONPATH="$WORK" "$PY" "$ROOT/scripts/build-melon-ko-lexicon.py" "$WORK/cmudict.dict" "$WORK/ko-pron.tsv"
"$PY" "$ROOT/scripts/build-melon-light-lexicon.py" "$WORK/ko-pron.tsv" "$WORK/nikl-loanwords.txt" "$WORK/light-lexicon.tsv"
for f in cmudict.dict ko-pron.tsv light-lexicon.tsv; do
    gzip -n -9 -c "$WORK/$f" > "$OUT/$f.bin"
done
cp "$ROOT/scripts/melon-asset-notices.txt" "$OUT/ATTRIBUTION.txt"
