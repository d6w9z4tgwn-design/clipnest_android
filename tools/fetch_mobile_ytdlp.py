"""Fetch the official portable yt-dlp zipapp with its published SHA-256, for APK packaging."""
import hashlib
import json
from pathlib import Path
import re
import sys

root = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(root.parent/'youtube_lite_app'))
from ytdlp_update import download, RELEASE_API, VERSION

release = json.loads(download(RELEASE_API, 2*1024*1024))
version = release.get('tag_name', '')
if not VERSION.fullmatch(version) or release.get('prerelease') or release.get('draft'):
    raise SystemExit('Invalid stable release metadata')
base = f'https://github.com/yt-dlp/yt-dlp/releases/download/{version}/'
sums = download(base+'SHA2-256SUMS', 128*1024).decode('ascii')
expected = next((line.split()[0] for line in sums.splitlines()
    if len(line.split()) == 2 and line.split()[1].lstrip('*') == 'yt-dlp'), '')
content = download(base+'yt-dlp', 32*1024*1024)
if not re.fullmatch('[a-f0-9]{64}', expected) or hashlib.sha256(content).hexdigest() != expected:
    raise SystemExit('SHA-256 mismatch')
target = root/'.private/mobile-assets/tools'
target.mkdir(parents=True, exist_ok=True)
(target/'yt-dlp').write_bytes(content)
info = {'version':version, 'sha256':expected, 'bytes':len(content), 'source':base+'yt-dlp'}
(target/'yt-dlp.json').write_text(json.dumps(info, indent=2)+'\n')
print(json.dumps(info))
