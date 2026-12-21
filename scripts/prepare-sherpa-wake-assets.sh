#!/usr/bin/env bash
set -euo pipefail
root=app/src/main/assets/wake-ko
mkdir -p "$root" app/libs app/src/main/assets/third_party
hf=https://huggingface.co/kairess/ko-kws-zipformer-tiny/resolve/c2430dd975019802a68077e0fc4dd0521ae193e9
aar=https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar
fetch() {
  curl --fail --silent --show-error --location --retry 4 --connect-timeout 20 "$1" -o "$2"
  printf '%s  %s\n' "$3" "$2" | sha256sum -c -
}
fetch "$aar" app/libs/sherpa-onnx-kws.aar 0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087
fetch "$hf/encoder.int8.onnx" "$root/encoder.int8.onnx" af27dc0c6513d84a310b300cd8757d95b24911e2374f8dc83af5162b4f28b331
fetch "$hf/decoder.int8.onnx" "$root/decoder.int8.onnx" 2869dbec007411fbc19f0106e2995033d7de068fffdee8880ba479a12130c4ed
fetch "$hf/joiner.int8.onnx" "$root/joiner.int8.onnx" 3c8d9607af03973f0ecf78ab7f152d8a8b6e9764cd2014f4273e8f14fa53e196
fetch "$hf/tokens.txt" "$root/tokens.txt" 5ba64ac2c01404eb94393c844f8b009dff396dc286c79390cd9557b927f4e2ba
scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT
fetch "$hf/bpe.model" "$scratch/bpe.model" 093fff9881e5192bd5ee69675f91c283ea9eef8b411bb24708bdc2671214dd99
python3 -m venv "$scratch/env"
"$scratch/env/bin/pip" -q install "sentencepiece==0.2.1"
"$scratch/env/bin/python" - "$scratch/bpe.model" "$root" <<'PY'
import pathlib,sys
import sentencepiece
sp=sentencepiece.SentencePieceProcessor(model_file=sys.argv[1])
root=pathlib.Path(sys.argv[2])
valid={line.rsplit(" ",1)[0] for line in (root/"tokens.txt").read_text(encoding="utf-8").splitlines()}
rows=[]
for i in range(sp.get_piece_size()):
    piece=sp.id_to_piece(i)
    if piece in valid and all(c=="▁" or "가"<=c<="힣" for c in piece):
        rows.append(f"{piece}\t{sp.get_score(i):.9f}")
actual=sp.encode("아리야",out_type=str)
assert actual==["▁아","리","야"] and all(x in valid for x in actual)
(root/"pieces.tsv").write_text("\n".join(rows)+"\n",encoding="utf-8")
print("KOREAN_WAKE_TOKENIZATION_VERIFIED",len(rows))
PY
curl -fsSL --retry 3 https://www.apache.org/licenses/LICENSE-2.0.txt -o app/src/main/assets/third_party/Sherpa-KWS-LICENSE
cat > app/src/main/assets/third_party/Sherpa-KWS-NOTICE <<'TXT'
sherpa-onnx Android SDK, v2.0.4 (Apache-2.0), https://github.com/k2-fsa/sherpa-onnx
Korean streaming KWS weights and tokenizer: kairess/ko-kws-zipformer-tiny, revision c2430dd975019802a68077e0fc4dd0521ae193e9 (Apache-2.0).
https://huggingface.co/kairess/ko-kws-zipformer-tiny
TXT
