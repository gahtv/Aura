"""Delay or fail selected GETs to the local disposable Jellyfin fixture."""

import argparse
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import re
import time
from urllib.parse import urlsplit


class FixtureProxy(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def forward(self):
        url = urlsplit(self.path)
        if url.netloc not in ("", "10.0.2.2:8096", "127.0.0.1:8096"):
            self.send_error(403)
            return
        target = url.path + (f"?{url.query}" if url.query else "")
        mode = self.server.mode_file.read_text().strip() if self.server.mode_file.exists() else ""
        if self.command == "GET" and self.server.match.search(target):
            if mode == "error":
                self.send_error(503)
                return
            if mode == "stall":
                deadline = time.monotonic() + 45
                while time.monotonic() < deadline:
                    time.sleep(0.1)
                    if not self.server.mode_file.exists() or self.server.mode_file.read_text().strip() != "stall":
                        break
        headers = {key: value for key, value in self.headers.items()
                   if key.lower() not in {"host", "connection", "proxy-connection", "proxy-authorization"}}
        body = self.rfile.read(int(self.headers.get("Content-Length", 0))) or None
        upstream = HTTPConnection("127.0.0.1", 8096, timeout=60)
        try:
            upstream.request(self.command, target, body, headers)
            response = upstream.getresponse()
            self.send_response(response.status)
            for key, value in response.getheaders():
                if key.lower() not in {"connection", "transfer-encoding"}:
                    self.send_header(key, value)
            self.end_headers()
            while chunk := response.read(65536):
                self.wfile.write(chunk)
        except (BrokenPipeError, ConnectionResetError):
            pass
        finally:
            upstream.close()

    do_GET = do_HEAD = do_POST = do_DELETE = forward


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode_file", type=Path, help="empty for normal traffic, stall, or error")
    parser.add_argument("match", type=re.compile, help="regex matching the path and query of GETs to intercept")
    args = parser.parse_args()
    with ThreadingHTTPServer(("127.0.0.1", 18096), FixtureProxy) as server:
        server.mode_file = args.mode_file
        server.match = args.match
        server.serve_forever()
