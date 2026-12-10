"""Runs the existing ClipNest server inside this Android process, never on a PC."""
import hashlib
import hmac
import json
import os
from pathlib import Path
import secrets
import subprocess
import threading
import uuid
from http.cookies import SimpleCookie
from urllib.parse import urlsplit

_server = None
_origin = None
_lock = threading.Lock()


def export_path(identifier):
    import re
    if not re.fullmatch('[a-f0-9]{32}', identifier):
        raise ValueError('Invalid export ID')
    path = Path(os.environ['CLIPNEST_DATA_DIR'])/'mobile-exports'/(identifier+'.json')
    if not path.is_file() or path.stat().st_size > 4*1024*1024:
        raise ValueError('Export is missing')
    return str(path)


def start(directory):
    global _server, _origin
    with _lock:
        if _server:
            return _origin
        os.environ['CLIPNEST_DATA_DIR'] = directory
        from java import jclass
        tools = jclass('jp.clipnest.android.NativeTools')
        rvc = jclass('jp.clipnest.android.AndroidRvc')
        paths = json.loads(str(tools.paths()))
        import app
        import app_runtime
        import ytdlp_update
        from youtube_service import YtDlpService, YtDlpRunner
        token = secrets.token_hex(32)
        rvc.setSessionToken(token)
        data = Path(directory)
        app_runtime.setup_user_data(data)
        app_runtime.configure_logging(data)

        def execute(command, **options):
            try:
                result = json.loads(str(tools.execute(json.dumps(command), options.get('input'),
                    int(options.get('timeout', 60)), uuid.uuid4().hex)))
                return subprocess.CompletedProcess(command, result['returncode'], result['stdout'], result['stderr'])
            except Exception as error:
                import logging
                logging.getLogger('clipnest').exception('Android executable failed')
                raise OSError('Android処理が終了・タイムアウトしました。') from error

        class AndroidUpdater(ytdlp_update.YtDlpUpdater):
            def install(self):
                # Official portable Python zipapp, not a Linux glibc executable.
                release = json.loads(self.fetch(ytdlp_update.RELEASE_API, 2*1024*1024))
                version = release.get('tag_name', '')
                if not ytdlp_update.VERSION.fullmatch(version) or release.get('prerelease') or release.get('draft'):
                    raise ValueError('Invalid release')
                base = f'https://github.com/yt-dlp/yt-dlp/releases/download/{version}/'
                sums = self.fetch(base+'SHA2-256SUMS', 128*1024).decode('ascii')
                expected = next((line.split()[0] for line in sums.splitlines()
                    if len(line.split()) == 2 and line.split()[1].lstrip('*') == 'yt-dlp'), '')
                content = self.fetch(base+'yt-dlp', 32*1024*1024)
                if hashlib.sha256(content).hexdigest() != expected:
                    raise ValueError('Hash mismatch')
                target = data/'tools'/f'android-yt-dlp-{version}'
                temporary = data/'tools'/f'.download-{uuid.uuid4().hex}'
                try:
                    temporary.write_bytes(content)
                    result = execute([paths['python'], str(temporary), '--version'], timeout=30)
                    if result.returncode or result.stdout.strip() != version:
                        raise ValueError('Unsupported runtime')
                    temporary.replace(target)
                    app_runtime.atomic_json(data/'tools/android-active.json', {'name':target.name, 'sha256':expected})
                finally:
                    temporary.unlink(missing_ok=True)
                return version

            def reset(self):
                (data/'tools/android-active.json').unlink(missing_ok=True)
                return {'state':'done', 'message':'次の取得から同梱版を使用します。履歴・設定は変更していません。'}

        class AndroidYoutube(YtDlpService):
            def __init__(self):
                super().__init__(runner=YtDlpRunner((paths['python'], paths['ytdlp']), 'android', '設定 → yt-dlpを更新'),
                    auto_discover=False, command_runner=execute, search_timeout=120, stream_timeout=120, version_timeout=15)
            def _run(self, arguments, **options):
                import logging
                import re
                script = paths['ytdlp']
                try:
                    info = json.loads((data/'tools/android-active.json').read_text())
                    name = info['name']
                    if name.startswith('android-yt-dlp-') and '/' not in name:
                        candidate = data/'tools'/name
                        if hashlib.sha256(candidate.read_bytes()).hexdigest() == info['sha256']:
                            script = str(candidate)
                except (OSError, ValueError, KeyError):
                    pass
                result = execute([paths['python'], script, '--ffmpeg-location', paths['ffmpeg'], *arguments],
                    timeout=options.get('timeout', 60), input=options.get('input_text'))
                if result.returncode:
                    # Keep diagnostics useful without retaining media URLs,
                    # request tokens, cookies, or the user's search text.
                    detail = re.sub(r'https?://\S+', '<url>', (result.stderr or result.stdout))
                    detail = re.sub(r'(?i)(cookie|authorization):[^\r\n]*', r'\1:<redacted>', detail)
                    logging.getLogger('clipnest').warning('Android yt-dlp failed rc=%s: %s', result.returncode, detail[-2400:])
                return result
            def _runtime_arguments(self):
                return ['--js-runtimes', 'quickjs:'+paths['quickjs']]
            def local_status(self):
                result = super().local_status()
                result['runtimes'] = {'quickjs':True}
                result['runtimeDetails'] = {'quickjs':{'available':True,'supported':True,'message':'Android内蔵'}}
                return result

        class AndroidRvcService:
            def __init__(self, *args): pass
            @staticmethod
            def status(): return json.loads(str(rvc.status()))
            @staticmethod
            def get(job_id):
                try: return json.loads(str(rvc.get(job_id)))
                except Exception: raise ValueError('変換結果が見つかりません。') from None
            @staticmethod
            def audio(job_id, stem):
                try: return Path(str(rvc.audioPath(job_id, stem))).read_bytes()
                except Exception: raise ValueError('変換音声がまだ準備できていません。') from None
            @staticmethod
            def start(payload, origin):
                try: return json.loads(str(rvc.start(json.dumps(payload), origin)))
                except Exception as error:
                    message = str(error)
                    raise RuntimeError('変換を実行中です。完了または中止を待ってください。' if '実行中' in message else 'モデルと変換区間を確認してください。') from None
            @staticmethod
            def cancel(job_id):
                try: return json.loads(str(rvc.cancel(job_id)))
                except Exception: raise ValueError('変換処理が見つかりません。') from None
            @staticmethod
            def import_model(*args): raise ValueError('Android用モデルパックを「モデルを読み込む」から選んでください。')

        app.RVCService = AndroidRvcService
        app.YtDlpUpdater = AndroidUpdater
        app.APP_VERSION = '2.5.2-android.10'
        app.dependency_report = lambda settings, service: {
            'appVersion':app.APP_VERSION, 'platform':'Android', 'architecture':'arm64-v8a', 'packaged':True,
            'ytDlp':service.local_status(), 'ffmpeg':True,
            'notes':['ClipNestの処理・履歴・RVCはこの端末内です。検索・メディア取得はYouTubeへ接続します。',
                     'RVCは高速分離またはMDX-Netを選び、CPUで5.5秒ずつ2本並列変換します。VOICEVOXエンジン・WhisperはこのAPKには未搭載です。']}
        service = AndroidYoutube()
        library = app.LibraryService(data/'clipnest.sqlite3')
        settings = app_runtime.Settings(data)
        base_handler = app.create_handler(service, library=library, settings=settings)

        class Handler(base_handler):
            def log_message(self, *args): pass  # Never log bootstrap token, URLs or search terms.
            def authenticated(self):
                cookies = SimpleCookie()
                try: cookies.load(self.headers.get('Cookie', ''))
                except Exception: return False
                value = cookies.get('clipnest_session')
                return value is not None and hmac.compare_digest(value.value, token) and self._api_request_allowed()
            def do_GET(self):
                if self.path == '/bootstrap/'+token and self._api_request_allowed():
                    self.send_response(302)
                    self.send_header('Set-Cookie', 'clipnest_session='+token+'; HttpOnly; SameSite=Strict; Path=/')
                    self.send_header('Location', '/')
                    self.send_header('Cache-Control', 'no-store')
                    self.send_header('Referrer-Policy', 'no-referrer')
                    self.send_header('Content-Length', '0')
                    self.end_headers()
                    return
                if not self.authenticated():
                    self._send_error_json(403, 'unauthorized', 'ClipNestアプリから開いてください。')
                    return
                if urlsplit(self.path).path == '/api/android/status':
                    self._send_json({'platform':'android','version':app.APP_VERSION,'rvcChunkSeconds':5.5})
                    return
                if urlsplit(self.path).path == '/core/android.css':
                    self._send_bytes((Path(__file__).parent/'static/core/android.css').read_bytes(), content_type='text/css; charset=utf-8')
                    return
                super().do_GET()
            def do_POST(self):
                if not self.authenticated():
                    self._send_error_json(403, 'unauthorized', 'ClipNestアプリから操作してください。')
                    return
                if urlsplit(self.path).path == '/api/android/export':
                    try:
                        size = int(self.headers.get('Content-Length', '0'))
                        if self.headers.get('Transfer-Encoding') or not 0 < size <= 4*1024*1024:
                            raise ValueError('size')
                        self.connection.settimeout(10)
                        payload = json.loads(self.rfile.read(size))
                        content = payload['content']
                        if not isinstance(content, str): raise ValueError('format')
                        json.loads(content)
                        folder = data/'mobile-exports'
                        folder.mkdir(exist_ok=True)
                        # Only this app's temporary export copies, never the user's saved document.
                        for old in sorted(folder.glob('*.json'), key=lambda p:p.stat().st_mtime)[:-2]: old.unlink()
                        identifier = uuid.uuid4().hex
                        (folder/(identifier+'.json')).write_text(content, encoding='utf-8')
                        self._send_json({'url':'/android/export/'+identifier})
                    except (OSError, ValueError, KeyError, TypeError):
                        self._send_error_json(400, 'invalid_export', '保存データが大きすぎるか、形式が不正です。')
                    return
                super().do_POST()
            def do_HEAD(self):
                if not self.authenticated():
                    self.send_response(403)
                    self.send_header('Content-Length', '0')
                    self.end_headers()
                    return
                super().do_HEAD()

        # A stable origin preserves playlists, bookmarks and module settings in WebView localStorage.
        port_file = data/'android-port.json'
        if port_file.exists():
            port = json.loads(port_file.read_text())['port']
            if type(port) is not int or not 1024 <= port <= 65535:
                raise RuntimeError('保存されたポート設定が不正です。')
            _server = app.LimitedThreadingHTTPServer(('127.0.0.1', port), Handler)
        else:
            for _ in range(20):
                try:
                    _server = app.LimitedThreadingHTTPServer(('127.0.0.1', 23000+secrets.randbelow(7000)), Handler)
                    break
                except OSError:
                    continue
            if _server is None:
                raise RuntimeError('端末内の通信ポートを確保できませんでした。')
            app_runtime.atomic_json(port_file, {'port':_server.server_port})
        threading.Thread(target=_server.serve_forever, daemon=True, name='ClipNest-Android').start()
        _origin = f'http://127.0.0.1:{_server.server_port}/bootstrap/{token}'
        return _origin
