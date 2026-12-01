#!/usr/bin/env python3
"""Read-only reconnaissance of cinema sources (public pages only, no auth/bypass)."""
import json, re, sys, urllib.request, urllib.error, ssl, time
UA = "Mozilla/5.0 (Linux; Android 14) NoodleCinemaProbe/1.0"
TARGETS = [
 "https://kinobox.io/", "https://kinobox.io/robots.txt", "https://kinobox.io/sitemap.xml",
 "https://kinobox.tv/", "https://kinobox.tv/robots.txt", "https://api.kinobox.tv/api/players?kinopoisk=326",
 "https://kinobox.tv/api/players?kinopoisk=326", "https://kinobox.tv/api/players/main?kinopoisk=326",
 "https://seasonvar.ru/", "https://seasonvar.ru/robots.txt", "https://seasonvar.ru/sitemap.xml",
 "https://www.seasonvar.ru/", "https://seasonvar.org/", "https://seasonvar.net/",
]
def get(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept-Language": "ru,en;q=0.8"})
    t = time.time()
    try:
        r = urllib.request.urlopen(req, timeout=20, context=ssl.create_default_context())
        body = r.read(600000)
        return dict(url=url, final=r.geturl(), status=r.status, ctype=r.headers.get("content-type"), size=len(body), ms=int((time.time()-t)*1000), headers={k:v for k,v in r.headers.items() if k.lower() in ("server","x-powered-by","cf-ray","set-cookie","link")}, body=body.decode("utf-8","replace"))
    except urllib.error.HTTPError as e:
        b = e.read(20000).decode("utf-8","replace")
        return dict(url=url, status=e.code, error=str(e), headers=dict(e.headers), body=b, ms=int((time.time()-t)*1000))
    except Exception as e:
        return dict(url=url, status=0, error=repr(e), body="", ms=int((time.time()-t)*1000))
out = []
for u in TARGETS:
    r = get(u); b = r.pop("body")
    if b:
        r["title"] = (re.search(r"<title[^>]*>(.*?)</title>", b, re.S|re.I) or [None, None])[1]
        r["scripts"] = re.findall(r'<script[^>]+src="([^"]+)"', b)[:25]
        r["links"] = sorted(set(re.findall(r'href="(/[^"#?]{1,80})"', b)))[:80]
        r["jsonld"] = len(re.findall(r"application/ld\+json", b))
        r["forms"] = re.findall(r"<form[^>]*>", b)[:5]
        r["has_next_data"] = "__NEXT_DATA__" in b or "__NUXT__" in b
        r["head"] = b[:3000]
    out.append(r); print(u, r.get("status"), r.get("final"), r.get("size"), r.get("title"), flush=True)
json.dump(out, open(sys.argv[1], "w"), ensure_ascii=False, indent=1)
