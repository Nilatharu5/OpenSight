import http.server
import json
import os
import re
import socketserver
import time
from email.parser import BytesParser
from email.policy import HTTP
from pathlib import Path

PORT = int(os.environ.get("PORT", "8096"))
KEY = os.environ["UPLOAD_KEY"]
DATA = Path(os.environ.get("DATA_DIR", "/home/ec2-user/opensight_photos"))
MAX_BYTES = 10 * 1024 * 1024
SAFE = re.compile(r"[^a-z0-9_]+")
recent = {}


def clean(value, fallback):
    v = SAFE.sub("_", (value or "").strip().lower()).strip("_")[:48]
    return v or fallback


class Handler(http.server.BaseHTTPRequestHandler):
    def reply(self, code, body):
        data = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        if self.headers.get("X-Upload-Key", "") != KEY:
            return self.reply(403, {"ok": False})
        ip = self.headers.get("X-Real-IP", self.client_address[0])
        now = time.time()
        times = [t for t in recent.get(ip, []) if now - t < 60]
        if len(times) >= 120:
            return self.reply(429, {"ok": False, "retry_after": 30})
        times.append(now)
        recent[ip] = times
        size = int(self.headers.get("Content-Length", "0"))
        if size <= 0 or size > MAX_BYTES:
            return self.reply(413, {"ok": False})
        raw = self.rfile.read(size)
        head = ("Content-Type: " + self.headers.get("Content-Type", "") + "\r\n\r\n").encode()
        msg = BytesParser(policy=HTTP).parsebytes(head + raw)
        fields = {}
        photo = None
        for part in msg.iter_parts():
            name = part.get_param("name", header="content-disposition")
            if name == "photo":
                photo = part.get_payload(decode=True)
            elif name:
                fields[name] = part.get_content().strip()
        if not photo or photo[:3] != b"\xff\xd8\xff":
            return self.reply(400, {"ok": False})
        label = clean(fields.get("label"), "unlabeled")
        device = clean(fields.get("device"), "unknown")
        folder = DATA / label
        folder.mkdir(parents=True, exist_ok=True)
        name = f"{label}_{device}_{time.strftime('%Y%m%d_%H%M%S')}_{int(now * 1000) % 1000:03d}.jpg"
        (folder / name).write_bytes(photo)
        self.reply(200, {"ok": True})

    def log_message(self, *args):
        pass


class Server(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True


if __name__ == "__main__":
    DATA.mkdir(parents=True, exist_ok=True)
    Server(("127.0.0.1", PORT), Handler).serve_forever()
