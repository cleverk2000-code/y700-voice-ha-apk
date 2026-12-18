"""Build the exact general word-pair data used in the clean-ASR benchmark."""
from pathlib import Path
import re
import sys
from wordfreq import zipf_frequency

korean, official, target = map(Path, sys.argv[1:])
pairs = {}
for line in korean.read_text(encoding="utf-8").splitlines():
    word, *forms = line.split("\t")
    for form in forms:
        if form:
            pairs[word, form] = 0
official_count = 0
for line in official.read_text(encoding="utf-8").splitlines():
    if line.startswith("#") or "\t" not in line:
        continue
    en, ko = line.split("\t", 1)
    en, ko = en.strip(), re.sub(r"[\s·-]+", "", ko.strip())
    if re.fullmatch(r"[A-Za-z][A-Za-z '\-]{0,39}", en) and re.fullmatch(r"[가-힣]{1,20}", ko):
        pairs[en.lower(), ko] = 1
        official_count += 1
assert len(pairs) > 140000 and official_count == 31778, (len(pairs), official_count)
freq = {}
with target.open("w", encoding="utf-8", newline="\n") as file:
    for (word, ko), flag in sorted(pairs.items()):
        if word not in freq:
            freq[word] = round(min(7, max(0, zipf_frequency(word, "en"))), 1)
        file.write(f"{word}\t{ko}\t{freq[word]}\t{flag}\n")
print("MELON_LIGHT_ASSET", len(pairs), official_count, flush=True)
