#!/usr/bin/env python3
import urllib.request,re
for u in ["https://dl.google.com/dl/android/maven2/androidx/navigation/navigation-compose/maven-metadata.xml",
          "https://dl.google.com/dl/android/maven2/androidx/compose/material3/material3/maven-metadata.xml",
          "https://dl.google.com/dl/android/maven2/androidx/test/ext/junit/maven-metadata.xml",
          "https://repo1.maven.org/maven2/org/robolectric/robolectric/maven-metadata.xml",
          "https://repo1.maven.org/maven2/org/json/json/maven-metadata.xml",
          "https://repo1.maven.org/maven2/io/coil-kt/coil3/coil-compose/maven-metadata.xml"]:
    try:
        x=urllib.request.urlopen(u,timeout=20).read().decode()
        print(u.split('/')[-3], "latest", re.findall(r'<latest>(.*?)</latest>',x), "release", re.findall(r'<release>(.*?)</release>',x), "tail", re.findall(r'<version>(.*?)</version>',x)[-4:])
    except Exception as e: print(u, repr(e))
