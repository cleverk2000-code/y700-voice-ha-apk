import json,re,urllib.parse,urllib.request,concurrent.futures
pairs=[("Through the Night","IU"),("밤편지","아이유"),("Good Day","IU"),("좋은 날","아이유")]
def norm(s):return re.sub(r'[\W_]','',s.casefold())
accepted={norm(s) for s in ("Through the Night","밤편지","Good Day","좋은 날","Through the Night (밤편지)","밤편지 (Through the Night)","Good Day (좋은 날)","좋은 날 (Good Day)")}
def search(pair):
    url="https://lrclib.net/api/search?"+urllib.parse.urlencode(dict(track_name=pair[0],artist_name=pair[1]))
    req=urllib.request.Request(url,headers={"User-Agent":"Y700 Slideshow verification / role-only diagnostic (no collection)"})
    try:
        with urllib.request.urlopen(req,timeout=15) as r:data=json.load(r)
        rows=[]
        for x in data:
            if norm(x.get("trackName","")) not in accepted or norm(x.get("artistName","")) not in {"iu","아이유","iu아이유","아이유iu"}:continue
            rows.append(dict(id=x["id"],title=x["trackName"],artist=x["artistName"],duration=x["duration"],synced=bool(x.get("syncedLyrics"))))
        return dict(query=pair,records=rows)
    except Exception as e:return dict(query=pair,error=type(e).__name__,status=getattr(e,"code",None))
with concurrent.futures.ThreadPoolExecutor(max_workers=2) as p:
    for row in p.map(search,pairs): print(json.dumps(row,ensure_ascii=False),flush=True)
