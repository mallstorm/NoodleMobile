#!/usr/bin/env python3
import re, urllib.request, urllib.error, ssl
UA="Mozilla/5.0 (Linux; Android 14) NoodleCinemaProbe/1.0"
def get(u, n=1500000):
    try:
        r=urllib.request.urlopen(urllib.request.Request(u,headers={"User-Agent":UA,"Accept-Language":"ru,en;q=0.8"}),timeout=25,context=ssl.create_default_context())
        return r.read(n).decode("utf-8","replace")
    except Exception as e: return repr(e)
def sec(t): print("\n=====",t,flush=True)
def clean(b): 
    b=re.sub(r'<script.*?</script>|<svg.*?</svg>|<style.*?</style>','',b,flags=re.S); return re.sub(r'\s+',' ',b)
b=get("https://kinobox.io/movies"); sec("KB card html")
m=re.search(r'<a[^>]+href="/(?:movie|tv)/[^"]+"[^>]*>.{0,900}',b,re.S); print(m.group(0)[:1100] if m else "none")
sec("KB filters/links"); print(sorted(set(re.findall(r'href="(/movies\?[^"]*)"',b)))[:25]); print(re.findall(r'<(?:select|input|button)[^>]*(?:name|aria-label)="[^"]*"[^>]*>',b)[:15])
sec("KB RSC list payload"); 
parts=re.findall(r'self\.__next_f\.push\(\[1,"(.*?)"\]\)</script>',b,re.S); t="".join(parts)
for m in list(re.finditer(r'"total":28025',t))[:1]: print(t[max(0,m.start()-900):m.start()+300])
for m in list(re.finditer(r'"queryKey"',t))[:6]: print("QK",t[m.start():m.start()+200])
sec("KB tv genres/years in RSC"); b2=get("https://kinobox.io/tv/rik-i-morti-2013"); t2="".join(re.findall(r'self\.__next_f\.push\(\[1,"(.*?)"\]\)</script>',b2,re.S))
for k in ['\\"genres\\"','\\"countries\\"','\\"ageRating\\"','\\"runtime\\"','\\"ratings\\"','\\"kinopoiskRating\\"']:
    i=t2.find(k); print(k, t2[max(0,i-100):i+300].replace("\\\\",""))
sec("SV serial after description"); s=get("https://seasonvar.ru/serial-10063-VVS_Sekrety_Superbrendov_pshjkux.html"); c=clean(s)
i=c.find('pgs-sinfo-info'); j=c.find('</p>',i); print(c[j:j+4500])
sec("SV serial player/season/translate markup"); 
for m in re.finditer(r'<(?:div|ul|li|a)[^>]*(?:data-translate|data-season|pgs-seaslist|pgs-trans|data-click="[a-z]+")[^>]*>[^<]{0,80}',s): print(re.sub(r'\s+',' ',m.group(0))[:240])
sec("SV allSeasons structure"); a=clean(get("https://seasonvar.ru/?mode=allSeasons")); i=a.find('<div class="wrapper"'); k=a.find('allseasons'); print(len(a)); print(a[k-200:k+2500] if k>0 else a[i+1500:i+4500])
sec("SV serial urls pattern in sitemap1"); import gzip,io
try:
    r=urllib.request.urlopen(urllib.request.Request("https://seasonvar.ru/sitemap1.xml.gz",headers={"User-Agent":UA}),timeout=30); x=gzip.decompress(r.read()).decode("utf-8","replace"); print(len(x)); print(x[:1200])
except Exception as e: print(repr(e))
