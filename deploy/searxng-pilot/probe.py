"""Measure public TikTok search coverage without downloading media."""
import concurrent.futures
import json
import re
from urllib.parse import urlencode, urlsplit
from urllib.request import urlopen

PHRASES = [
    "водитель чистит машину от снега прикол",
    "моноколесо прикол водитель",
    "покупатель увидел цену красной икры смешная реакция",
    "Дед Мороз на корпоративе смешная сценка",
]
ENGINES = ["google", "google videos", "bing", "duckduckgo", "brave"]

def probe(pair):
    phrase, engine = pair
    try:
        query = urlencode(dict(q="site:tiktok.com " + phrase, engines=engine,
                               language="ru-RU", format="json"))
        with urlopen("http://127.0.0.1:18885/search?" + query, timeout=14) as response:
            data = json.load(response)
        urls = set()
        for row in data.get("results", []):
            url = urlsplit(row.get("url", ""))
            if url.scheme == "https" and url.netloc in ("tiktok.com", "www.tiktok.com") and re.fullmatch(
                r"/@[A-Za-z0-9_.]{1,32}/video/[0-9]{5,24}", url.path
            ):
                urls.add("https://www.tiktok.com" + url.path)
        return dict(phrase=phrase, engine=engine, total=len(data.get("results", [])),
                    unavailable=data.get("unresponsive_engines", []), videos=sorted(urls))
    except (OSError, ValueError) as error:
        return dict(phrase=phrase, engine=engine, error=str(error))

if __name__ == "__main__":
    with concurrent.futures.ThreadPoolExecutor(5) as pool:
        for report in pool.map(probe, ((p, e) for p in PHRASES for e in ENGINES)):
            print(json.dumps(report, ensure_ascii=False), flush=True)
