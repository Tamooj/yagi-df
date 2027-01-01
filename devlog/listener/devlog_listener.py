"""DEVELOPMENT ONLY. Desktop listener for the phone's dev telemetry (see ../README.md).

Accepts TCP connections, reads newline-delimited messages (JSON objects, or any text), and writes each to
    devlogs/<YYYYmmdd-HHMMSS>_<peer-ip>_<port>.jsonl   one file per connection
    devlogs/latest.jsonl                           the most recent connection (truncated when a new one starts)
adding "rx" (this PC's receive time, epoch ms) and "peer" to each JSON object so clock skew can be estimated
(rx - t). Non-JSON lines are wrapped as {"type": "raw", "line": ...}. One summary line per message on the console.

NO AUTHENTICATION, plain TCP: run it by hand on a trusted LAN while debugging, then stop it.
Usage:  python devlog/listener/devlog_listener.py [--host 0.0.0.0] [--port 9777] [--dir devlogs] [--quiet]
"""
import argparse
import json
import os
import socket
import sys
import threading
import time


class Listener:
    def __init__(self, host="0.0.0.0", port=9777, outdir="devlogs", quiet=False):
        self.outdir = outdir
        self.quiet = quiet
        os.makedirs(outdir, exist_ok=True)
        self.srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self.srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.srv.bind((host, port))
        self.srv.listen(5)
        self.srv.settimeout(0.5)
        self.port = self.srv.getsockname()[1]
        self.stop = threading.Event()
        self.latest_lock = threading.Lock()
        self.latest = None
        self.threads = []

    def say(self, text):
        if not self.quiet:
            print(text, flush=True)

    def serve_forever(self):
        self.say(f"listening on port {self.port}, writing to {os.path.abspath(self.outdir)}")
        while not self.stop.is_set():
            try:
                conn, addr = self.srv.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            t = threading.Thread(target=self.handle, args=(conn, addr), daemon=True)
            t.start()
            self.threads.append(t)
        self.srv.close()
        for t in self.threads:
            t.join(2.0)
        with self.latest_lock:
            if self.latest:
                self.latest.close()
                self.latest = None

    def shutdown(self):
        self.stop.set()

    def handle(self, conn, addr):
        peer = addr[0]
        stamp = time.strftime("%Y%m%d-%H%M%S")
        path = os.path.join(self.outdir, f"{stamp}_{peer.replace(':', '-')}_{addr[1]}.jsonl")   # port keeps same-second connections apart
        with self.latest_lock:
            if self.latest:
                self.latest.close()
            self.latest = open(os.path.join(self.outdir, "latest.jsonl"), "w", encoding="utf-8", buffering=1)
            latest = self.latest
        self.say(f"[{peer}] connected -> {path}")
        count = 0
        buf = b""
        conn.settimeout(0.5)
        with open(path, "w", encoding="utf-8", buffering=1) as f:
            while not self.stop.is_set():
                try:
                    data = conn.recv(65536)
                except socket.timeout:
                    continue
                except OSError:
                    break
                if not data:
                    break
                buf += data
                while b"\n" in buf:
                    raw, buf = buf.split(b"\n", 1)
                    line = raw.decode("utf-8", "replace").strip()
                    if not line:
                        continue
                    out = self.record(line, peer)
                    f.write(out + "\n")
                    try:
                        latest.write(out + "\n")
                    except ValueError:
                        pass                      # a newer connection replaced the latest file
                    count += 1
                    self.summary(peer, out, count)
        conn.close()
        self.say(f"[{peer}] disconnected after {count} messages")

    @staticmethod
    def record(line, peer):
        try:
            obj = json.loads(line)
            if not isinstance(obj, dict):
                obj = {"type": "raw", "line": line}
        except ValueError:
            obj = {"type": "raw", "line": line}
        obj["rx"] = int(time.time() * 1000)
        obj["peer"] = peer
        return json.dumps(obj, separators=(",", ":"))

    def summary(self, peer, out, count):
        obj = json.loads(out)
        kind = obj.get("type")
        if kind in ("hello", "log") or count <= 3 or count % 50 == 0:
            text = obj.get("msg") or obj.get("client") or ""
            skew = f" skew {obj['rx'] - obj['t']} ms" if isinstance(obj.get("t"), (int, float)) else ""
            self.say(f"[{peer}] #{count} {kind} {text}{skew}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=9777)
    ap.add_argument("--dir", default="devlogs")
    ap.add_argument("--quiet", action="store_true")
    a = ap.parse_args()
    lst = Listener(a.host, a.port, a.dir, a.quiet)
    try:
        lst.serve_forever()
    except KeyboardInterrupt:
        lst.shutdown()
        print("stopped")
    return 0


if __name__ == "__main__":
    sys.exit(main())
