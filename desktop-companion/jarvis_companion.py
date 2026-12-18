#!/usr/bin/env python3
"""Small, allow-listed JARVIS desktop companion. Python 3 standard library only.

Run on a trusted private network:
  Windows PowerShell: $env:JARVIS_TOKEN = "a-long-random-secret"; python jarvis_companion.py
  macOS/Linux:        JARVIS_TOKEN="a-long-random-secret" python3 jarvis_companion.py

The token must match the one saved in the JARVIS Android app.
"""
import ctypes
import hmac
import json
import os
import platform
import shutil
import subprocess
import webbrowser
from urllib.parse import urlparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HOST = os.environ.get("JARVIS_HOST", "0.0.0.0")
PORT = int(os.environ.get("JARVIS_PORT", "8765"))
TOKEN = os.environ.get("JARVIS_TOKEN", "")
if len(TOKEN) < 20:
    raise SystemExit("Set JARVIS_TOKEN to a random secret of at least 20 characters.")

def run_command(command, body=None):
    system = platform.system()
    if command == "show_status":
        return True, f"Connected to {platform.node()} ({system})."
    if command == "open_url":
        url = str(body.get("url", "")).strip()
        parsed = urlparse(url)
        if parsed.scheme != "https" or not parsed.netloc or parsed.username or parsed.password or len(url) > 2000:
            return False, "Only valid HTTPS website links can be opened."
        opened = webbrowser.open(url, new=2)
        return bool(opened), "Opened the website on your computer." if opened else "Could not open a browser on this computer."
    if command == "lock":
        if system == "Windows":
            return bool(ctypes.windll.user32.LockWorkStation()), "Lock request sent."
        if system == "Linux" and shutil.which("loginctl"):
            subprocess.run(["loginctl", "lock-session"], check=True, timeout=5)
            return True, "Lock request sent."
        if system == "Darwin":
            subprocess.run(["osascript", "-e", 'tell application "System Events" to keystroke "q" using {control down, command down}'], check=True, timeout=5)
            return True, "Display sleep request sent."
        return False, "Lock is not supported on this computer."
    if system == "Windows":
        keys = {"volume_up": 0xAF, "volume_down": 0xAE, "mute": 0xAD, "unmute": 0xAD}
        if command in keys:
            ctypes.windll.user32.keybd_event(keys[command], 0, 0, 0)
            ctypes.windll.user32.keybd_event(keys[command], 0, 2, 0)
            return True, f"{command.replace('_', ' ')} key sent."
    if system == "Linux" and shutil.which("pactl"):
        args = {
            "volume_up": ["pactl", "set-sink-volume", "@DEFAULT_SINK@", "+5%"],
            "volume_down": ["pactl", "set-sink-volume", "@DEFAULT_SINK@", "-5%"],
            "mute": ["pactl", "set-sink-mute", "@DEFAULT_SINK@", "1"],
            "unmute": ["pactl", "set-sink-mute", "@DEFAULT_SINK@", "0"],
        }.get(command)
        if args:
            subprocess.run(args, check=True, timeout=5)
            return True, f"{command.replace('_', ' ')} completed."
    if system == "Darwin" and command in {"volume_up", "volume_down", "mute", "unmute"}:
        script = {
            "volume_up": "set volume output volume (output volume of (get volume settings) + 5)",
            "volume_down": "set volume output volume (output volume of (get volume settings) - 5)",
            "mute": "set volume output muted true",
            "unmute": "set volume output muted false",
        }[command]
        subprocess.run(["osascript", "-e", script], check=True, timeout=5)
        return True, f"{command.replace('_', ' ')} completed."
    return False, "That command is not supported on this computer."

class Handler(BaseHTTPRequestHandler):
    def send_json(self, status, data):
        payload = json.dumps(data).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(payload)

    def do_GET(self):
        if self.path == "/health":
            return self.send_json(200, {"ok": True, "service": "jarvis-desktop-companion"})
        return self.send_json(404, {"error": "Not found"})

    def do_POST(self):
        if self.path != "/jarvis/command":
            return self.send_json(404, {"error": "Not found"})
        supplied = self.headers.get("X-Jarvis-Token", "")
        if not hmac.compare_digest(supplied, TOKEN):
            return self.send_json(401, {"error": "Unauthorized"})
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if size < 1 or size > 2048:
                return self.send_json(400, {"error": "Invalid request size"})
            body = json.loads(self.rfile.read(size))
            command = body.get("command")
            if command not in {"lock", "volume_up", "volume_down", "mute", "unmute", "show_status", "open_url"}:
                return self.send_json(400, {"error": "Command is not allowed"})
            ok, message = run_command(command, body)
            return self.send_json(200 if ok else 501, {"ok": ok, "message": message})
        except Exception:
            return self.send_json(500, {"error": "Command failed"})

    def log_message(self, fmt, *args):
        print("JARVIS:", fmt % args)

if __name__ == "__main__":
    print(f"JARVIS desktop companion listening on {HOST}:{PORT}")
    print("Only allow-listed commands are accepted. Keep this on a trusted private network.")
    ThreadingHTTPServer((HOST, PORT), Handler).serve_forever()
