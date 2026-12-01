#!/usr/bin/env python3
"""Deep read-only recon: structure of public pages, JS API hints. Prints to stdout."""
import re, sys, urllib.request, urllib.error, ssl, json
UA="Mozilla/5.0 (Linux; Android 14) NoodleCinemaProbe/1.0"
def get(u, n=700000):
    try:
        r=urllib.request.urlopen(urllib.request.Request(u,headers={"User-Agent":UA,"Accept-Language":"ru,en;q=0.8"}),timeout=25,context=ssl.create_default_context())
        return r.status, r.headers.get("content-type"), r.read(n).decode("utf-8","replace")
    except urllib.error.HTTPError as e: return e.code, None, e.read(5000).decode("utf-8","replace")
    except Exception as e: return 0, None, repr(e)
def sec(t): print("\n=====",t,"=====",flush=True)
def abs_(base,h):
    return urllib.request.urljoin(base,h)
def site(base, extra):
    sec(base+" robots"); print(get(base+"robots.txt")[2][:1500])
    s,c,b=get(base); sec(base+" home status %s %s len %d"%(s,c,len(b)))
    sec("meta/ld"); print(re.findall(r'<meta[^>]+(?:og:|description)[^>]*>',b)[:8]); print(re.findall(r'<script type="application/ld\+json">(.*?)</script>',b,re.S)[:2])
    hrefs=re.findall(r'href="([^"#]+)"',b); loc=sorted(set(h for h in hrefs if h.startswith('/') or base in h))
    sec("hrefs (%d)"%len(loc)); print("\n".join(loc[:150]))
    sec("scripts"); scr=re.findall(r'<script[^>]+src="([^"]+)"',b); print(scr)
    sec("inline script hints"); 
    for m in re.finditer(r'(fetch\(|/api/|\.ajax|XMLHttpRequest|playlist|playls|__NEXT_DATA__|window\.__)[^\n]{0,160}',b): print(m.group(0)[:200])
    sec("body sample (tags stripped of attrs for first 3500 chars after <body)")
    i=b.find("<body"); print(re.sub(r'\s+',' ',b[i:i+3500]))
    for sj in scr[:8]:
        u=abs_(base,sj)
        if not u.startswith(base): continue
        st,_,js=get(u,900000); sec("JS %s %s len %d"%(u,st,len(js)))
        ep=sorted(set(re.findall(r'["\'](/(?:api|ajax|v\d|json|playls|data|search)[^"\'\s]{0,80})["\']',js)))[:60]; print(ep)
        print(sorted(set(re.findall(r'https?://[a-z0-9.\-]+/[^"\'\s]{0,60}',js)))[:30])
    for path in extra(b,loc):
        u=abs_(base,path); st,c,pb=get(u); sec("PAGE %s %s %s len %d"%(u,st,c,len(pb)))
        print(re.findall(r'<title[^>]*>(.*?)</title>',pb,re.S)[:1]); print(re.findall(r'<script type="application/ld\+json">(.*?)</script>',pb,re.S)[:2])
        i=pb.find("<body"); print(re.sub(r'\s+',' ',pb[i:i+3000]))
        for m in re.finditer(r'(fetch\(|/api/|\.ajax|playlist|playls|data-id|data-url|iframe)[^\n]{0,160}',pb): print("HINT",m.group(0)[:200])
def pick(b,loc):
    out=[]
    for pat in (r'/(film|movie|serial|series|title|watch|cinema)[-/]',r'/(catalog|filter|genre|search|new|top|premier|serials|films)'):
        for h in loc:
            if re.search(pat,h) and h not in out: out.append(h); break
    return out[:3]
site("https://kinobox.io/",pick)
site("https://seasonvar.ru/",pick)
sec("sitemap seasonvar"); print(get("https://seasonvar.ru/sitemap.xml")[2][:1200])
