# SPDX-License-Identifier: GPL-3.0-only
"""Imita la lista de publicaciones de GitHub con un solo APK. Uso: publicaciones_simuladas.py archivo.apk"""
import json
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

APK = open(sys.argv[1], "rb").read()
RELEASE = {"tag_name": "v0.7.102-dev", "draft": False, "assets": [
    {"name": "app.apk", "size": len(APK), "browser_download_url": "http://10.0.2.2:8000/app.apk"}]}


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        path = self.path.split("?")[0]
        body = {"/releases": json.dumps([RELEASE]).encode(), "/app.apk": APK}.get(path)
        self.send_response(200 if body else 404)
        self.send_header("Content-Length", str(len(body or b"")))
        self.end_headers()
        self.wfile.write(body or b"")


HTTPServer(("0.0.0.0", 8000), Handler).serve_forever()
