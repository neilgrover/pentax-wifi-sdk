"""Exercise the built Windows distribution against a local simulated camera."""
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import subprocess
import tempfile
import threading

launcher = Path(__file__).resolve().parent / 'build/install/pentax-wifi/bin/pentax-wifi.bat'
state = {'filename': 'OLD.JPG', 'mode': 'immediate', 'posts': [], 'tv': '1/100', 'updates': [], 'focus': []}
jpeg = b'\xff\xd8example\xff\xd9'

class Camera(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def reply(self, status, body, kind='application/json'):
        if isinstance(body, dict):
            body = json.dumps(body).encode()
        self.send_response(status)
        self.send_header('Content-Length', str(len(body)))
        self.send_header('Content-Type', kind)
        self.end_headers()
        self.wfile.write(body)

    def body(self):
        return self.rfile.read(int(self.headers['Content-Length']))

    def do_PUT(self):
        assert self.path == '/v1/params/camera'
        body = self.body()
        state['updates'].append(body)
        if body:
            assert body == b'tv=1%2F200'
            state['tv'] = '1/200'
        self.reply(200, dict(errCode=200))

    def do_GET(self):
        if self.path == '/v1/props':
            self.reply(200, dict(errCode=200, model='K-1 II', tv=state['tv'], tvList=['1/100', '1/200']))
        elif self.path == '/v1/liveview':
            self.reply(200, b'--frame\r\n\r\n\xff\xd8\xff\xd9', 'multipart/x-mixed-replace')
        elif self.path == '/v1/photos/latest/info':
            self.reply(200, dict(errCode=200, captured=True, dir='100PENTX', file=state['filename']))
        elif self.path == '/v1/photos?storage=sd1':
            self.reply(200, dict(errCode=200, dirs=[dict(name='100PENTX', files=['NEW.JPG'])]))
        elif self.path == '/v1/photos/100PENTX/NEW.JPG?storage=sd1':
            self.reply(200, jpeg, 'image/jpeg')
        else:
            self.reply(200, dict(errCode=406))

    def do_POST(self):
        if self.path == '/v1/lens/focus':
            state['focus'].append(self.body())
            self.reply(200, dict(errCode=200, focused=True))
            return
        assert self.path == '/v1/camera/shoot'
        state['posts'].append(self.rfile.read(int(self.headers['Content-Length'])))
        mode = state['mode']
        if mode == 'reject':
            self.reply(412, dict(errCode=412))
        elif mode == 'unknown':
            self.reply(500, dict(errCode=500))
        elif mode == 'pending':
            state['filename'] = 'PENDING.JPG'
            self.reply(200, dict(errCode=200, captured=False))
        else:
            state['filename'] = 'NEW.JPG'
            self.reply(200, dict(errCode=200, captured=True, dir='100PENTX', file='NEW.JPG'))

server = ThreadingHTTPServer(('127.0.0.1', 0), Camera)
threading.Thread(target=server.serve_forever, daemon=True).start()

def cli(*args, code=0):
    result = subprocess.run([str(launcher), '--url', f'http://127.0.0.1:{server.server_port}', *args],
                            capture_output=True, text=True, timeout=15)
    assert result.returncode == code, (args, result)
    return result.stdout

try:
    assert 'K-1 II' in cli('info')
    assert 'Current: 1/100' in cli('setting', 'shutter')
    assert '1/200' in cli('set', 'shutter', '1/200')
    cli('green')
    assert state['updates'] == [b'tv=1%2F200', b'']
    assert 'Focus achieved' in cli('focus-at', '25', '75')
    assert state['focus'] == [b'pos=25,75']
    with tempfile.TemporaryDirectory() as folder:
        preview = Path(folder) / 'preview.jpg'
        cli('preview', str(preview))
        assert preview.read_bytes() == bytes.fromhex('ffd8ffd9')
    assert 'sd1\t100PENTX\tNEW.JPG' in cli('list', 'sd1')
    assert 'auto\t100PENTX\tNEW.JPG' in cli('shoot')
    state['mode'] = 'pending'
    assert 'PENDING.JPG' in cli('shoot', '--af')
    state['mode'] = 'reject'
    cli('shoot', code=3)
    state['mode'] = 'unknown'
    cli('shoot', code=4)
    assert state['posts'] == [b'', b'af=on', b'', b'']
    with tempfile.TemporaryDirectory() as folder:
        output = Path(folder) / 'photo.jpg'
        cli('download', 'sd1', '100PENTX', 'NEW.JPG', str(output))
        assert output.read_bytes() == jpeg
        cli('download', 'sd1', '100PENTX', 'NEW.JPG', str(output), code=1)
        cli('download', 'sd1', '100PENTX', 'MISSING.JPG', str(Path(folder) / 'missing.jpg'), code=1)
        assert list(Path(folder).iterdir()) == [output]
finally:
    server.shutdown()
    server.server_close()
print('Windows CLI smoke test passed: listing, capture outcomes, one POST per shot, and original downloads.')
