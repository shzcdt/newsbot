"""Public search index adapter. Depends on yt-dlp and FFmpeg in a dedicated environment."""
import concurrent.futures
import html
import json
from pathlib import Path
import re
import subprocess
import shutil
import sys
import urllib.parse
import urllib.request

import yt_dlp

URL = re.compile(r'https://www[.]tiktok[.]com/@[A-Za-z0-9_.]{1,32}/video/[0-9]{5,24}')
INDEX = re.compile(r'@([A-Za-z0-9_.]{1,32})\s*-\s*Tikwm.{0,300}?tikwm[.]com/video/([0-9]{5,24})', re.S | re.I)
FORMAT = 'best[format_id!*=download][format_note!*=?watermarked][vcodec!=none][acodec!=none][height<=1280]'


class Quiet:
    def debug(self, *_): pass
    warning = error = debug


def client(**params):
    return yt_dlp.YoutubeDL(dict(logger=Quiet(), quiet=True, cachedir=False, socket_timeout=8,
                                retries=0, extractor_retries=0, **params))


def public_links(phrase):
    query = urllib.parse.urlencode({'q': 'site:tiktok.com OR site:tikwm.com/video/ ' + phrase})
    req = urllib.request.Request('https://www.bing.com/search?' + query, headers={'User-Agent': 'Mozilla/5.0'})
    with urllib.request.urlopen(req, timeout=10) as response:
        page = urllib.parse.unquote(html.unescape(response.read(2_000_000).decode(errors='replace')))
    links = URL.findall(page)
    links.extend(f'https://www.tiktok.com/@{user}/video/{video}' for user, video in INDEX.findall(page))
    return list(dict.fromkeys(links))[:12]


def metadata(url):
    try:
        with client(writesubtitles=True) as downloader:
            info = downloader.extract_info(url, download=False, process=False)
            seconds = int(info['duration'])
            # Inspect public playback. The search payload exposes no author-permission claim.
            if not 3 <= float(info['duration']) <= 60 or not any(
                f.get('vcodec') not in (None, 'none') and f.get('acodec') not in (None, 'none')
                and 'download' not in (f.get('format_id') or '').lower()
                and 'watermarked' not in (f.get('format_note') or '').lower()
                and 0 < (f.get('height') or 0) <= 1280
                for f in info.get('formats', [])
            ):
                return None
            if (info.get('track') or '').lower() not in ('original sound', 'оригинальный звук'):
                return None
            lang = next(key for key in info['subtitles'] if key.lower().startswith(('rus', 'ru-')))
            with downloader.urlopen(info['subtitles'][lang][-1]['url']) as response:
                raw = response.read(64_000).decode()
        lines = (re.sub('<[^>]+>', '', line).strip() for line in raw.splitlines() if '-->' not in line)
        speech = ' '.join(dict.fromkeys(line for line in lines if re.search('[а-яА-ЯёЁ]', line)))
        if len(speech) > 550:
            speech = speech[:260].rsplit(' ', 1)[0] + ' … ' + speech[-280:].split(' ', 1)[-1]
        if len(re.findall('[а-яА-ЯёЁ]', speech)) >= 10:
            return dict(url=url, seconds=seconds, speech=speech, downloadEnabled=True)
    except Exception:
        return None
    return None


def download(url, output):
    if not URL.fullmatch(url) or metadata(url) is None:
        raise ValueError()
    output = Path(output)
    original = output.with_name('raw.mp4')
    with client(format=FORMAT, outtmpl=str(original), max_filesize=40_000_000, noplaylist=True) as downloader:
        if downloader.download([url]):
            raise ValueError()
    if not 0 < original.stat().st_size <= 40_000_000:
        raise ValueError()
    ffmpeg=shutil.which('ffmpeg')
    if not ffmpeg: raise ValueError()
    subprocess.run([ffmpeg, '-nostdin', '-v', 'error', '-xerror', '-i', str(original),
                    '-map', '0:v:0', '-map', '0:a:0', '-c:v', 'libx264', '-preset', 'fast',
                    '-pix_fmt', 'yuv420p', '-maxrate', '4500k', '-bufsize', '9000k',
                    '-c:a', 'aac', '-b:a', '128k', '-movflags', '+faststart',
                    str(output)], check=True, timeout=55)
    if not 0 < output.stat().st_size <= 43_000_000: raise ValueError()
    subprocess.run([ffmpeg, '-nostdin', '-v', 'error', '-xerror', '-i', str(output),
                    '-map', '0:v:0', '-map', '0:a:0', '-f', 'null', '-'], check=True, timeout=15)
    probe = subprocess.run([ffmpeg, '-nostdin', '-hide_banner', '-i', str(output), '-vn',
                            '-af', 'volumedetect', '-f', 'null', '-'], capture_output=True,
                           text=True, timeout=15, check=True)
    peak = re.search(r'max_volume: ([-.0-9]+) dB', probe.stderr)
    if not peak or float(peak[1]) < -50: raise ValueError()


if __name__ == '__main__':
    try:
        match sys.argv[1:]:
            case ['search', phrase]:
                with concurrent.futures.ThreadPoolExecutor(4) as pool:
                    print(json.dumps([row for row in pool.map(metadata, public_links(phrase)) if row][:8]))
            case ['inspect', *urls] if 1 <= len(urls) <= 10 and all(URL.fullmatch(url) for url in urls):
                with concurrent.futures.ThreadPoolExecutor(4) as pool:
                    print(json.dumps([row for row in pool.map(metadata, urls) if row][:8]))
            case ['download', url, output]:
                download(url, output)
            case _:
                sys.exit(2)
    except Exception:
        sys.exit(1)
