#!/usr/bin/env python3
"""Targeted read-only recon (allowed paths only: robots.txt respected). Prints to stdout."""
import re, json, urllib.request, urllib.error, ssl, codecs
UA="Mozilla/5.0 (Linux; Android 14) NoodleCinemaProbe/1.0"
def get(u, n=900000):
    try:
        r=urllib.request.urlopen(urllib.request.Request(u,headers={"User-Agent":UA,"Accept-Language":"ru,en;q=0.8"}),timeout=25,context=ssl.create_default_context())
        return r.status, r.headers.get("content-type"), r.read(n).decode("utf-8","replace")
    except urllib.error.HTTPError as e: return e.code, None, e.read(3000).decode("utf-8","replace")
    except Exception as e: return 0, None, repr(e)
def sec(t): print("\n=====",t,flush=True)
def rsc(b):
    parts=re.findall(r'self\.__next_f\.push\(\[1,"(.*?)"\]\)</script>',b,re.S)
    s="".join(parts)
    try: return codecs.decode(s.encode("latin1","ignore"),"unicode_escape").encode("latin1","ignore").decode("utf-8","replace")
    except Exception: return s
def around(t,key,w=700,n=2):
    for m in list(re.finditer(key,t))[:n]: print("…"+t[max(0,m.start()-w//3):m.start()+w].replace("\n"," ")+"…\n")
def skel(b,n=4500):
    i=b.find("<main"); b=b[i if i>0 else 0:]
    b=re.sub(r'<svg.*?</svg>','',b,flags=re.S); b=re.sub(r'<script.*?</script>','',b,flags=re.S)
    b=re.sub(r'\s(?:style|d|viewBox|fill|stroke\S*|aria-\S+|data-\S+|sizes|srcSet|loading|decoding)="[^"]*"','',b)
    b=re.sub(r'class="[^"]{60,}"','class="…"',b); return re.sub(r'\s+',' ',b)[:n]
K="https://kinobox.io"
for p in ["/movie/1-1-2011","/tv/rik-i-morti-2013"]:
    s,c,b=get(K+p); sec("KB %s %s %d"%(p,s,len(b))); t=rsc(b); print("rsc len",len(t))
    print("title/og:",re.findall(r'<meta (?:property="og:[a-z:]+"|name="description") content="[^"]*"',b)[:8])
    for k in ['"originalTitle"','"genres"','"countries"','"runtime"','"seasons"','"episodes"','"players"','"description"','"kinopoisk','"imdb']: print("KEY",k,k in t); 
    around(t,'"originalTitle"',1200,1); around(t,'"seasons"',1200,1); around(t,'"players"|"iframe"|"embed"',900,2)
    print("SKEL",skel(b,3000))
for p in ["/movies","/movies?page=2","/series","/new","/anime","/animation","/search?q=%D0%BC%D0%B0%D1%82%D1%80%D0%B8%D1%86%D0%B0","/genre/drama?page=2"]:
    s,c,b=get(K+p); sec("KB LIST %s %s %d"%(p,s,len(b))); t=rsc(b)
    print("cards",len(re.findall(r'href="/(?:movie|tv)/[^"]+"',b)),"titles",re.findall(r'<title>(.*?)</title>',b)[:1],"nextPage/links:",sorted(set(re.findall(r'href="([^"]*(?:page=|cursor)[^"]*)"',b)))[:6],"hasMore:",re.findall(r'"(?:hasMore|nextCursor|totalPages|page|total)":[^,}]{0,20}',t)[:6])
    around(t,'"slug"',600,1)
S="https://seasonvar.ru"
s,c,b=get(S+"/serial-10063-VVS_Sekrety_Superbrendov_pshjkux.html"); sec("SV serial %s %d"%(s,len(b)))
i=b.find('class="pgs-sinfo"'); print(re.sub(r'\s+',' ',b[i-50:i+6500]))
for m in re.finditer(r'(playls2|data-id-season|data-id-serial|translate|season)[^\n]{0,200}',b[i+6500:]): print("H",m.group(0)[:220])
for p in ["/rss.php","/?mode=allSeasons","/sitemap_index.xml"]:
    s,c,b=get(S+p); sec("SV %s %s %s %d"%(p,s,c,len(b))); print(re.sub(r'\s+',' ',b)[:2500])
s,c,b=get(S+"/"); sec("SV home blocks"); 
for m in re.finditer(r'<(?:h2|h3|div class="(?:sv-|new|lside|section)[^"]*")[^>]*>[^<]{3,80}',b): print(re.sub(r'\s+',' ',m.group(0))[:160])
j=b.find('class="content-wrap"'); print(re.sub(r'\s+',' ',re.sub(r'<script.*?</script>','',b[j:j+9000],flags=re.S)))
