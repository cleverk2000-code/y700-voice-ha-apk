"""Generate generic English-to-Korean pronunciation data using pinned Apache-2.0 g2pK."""
from collections import defaultdict
from pathlib import Path
import sys,re
from g2pk.english import convert_eng
source=Path(sys.argv[1]); target=Path(sys.argv[2])
words=defaultdict(list)
for line in source.read_text().splitlines():
    if line.startswith(";;;") or not line.strip():continue
    word,_,phones=line.partition(" ")
    word=word.split("(")[0].lower()
    if not re.fullmatch("[a-z]+(?:'[a-z]+)*",word):continue
    if len(words[word])>=3:continue
    pron=phones.split("#")[0].strip().split()
    try:k=convert_eng(word,{word:[pron]})
    except (ValueError,KeyError,IndexError):continue
    if re.fullmatch("[가-힣]+",k) and k not in words[word]:words[word].append(k)
words={k:v for k,v in words.items() if v}
assert len(words)>100000,len(words)
with target.open("w") as f:
    for w,pron in sorted(words.items()):f.write(w+"\t"+"\t".join(pron)+"\n")
print("G2PK_WORDS",len(words),flush=True)
