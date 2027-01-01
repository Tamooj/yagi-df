"""Tests for devlog_listener.py.   Run:  python -m unittest devlog/listener/test_devlog_listener.py -v"""
import json
import os
import socket
import sys
import tempfile
import threading
import time
import unittest

sys.path.insert(0, os.path.dirname(__file__))
from devlog_listener import Listener  # noqa: E402


class ListenerTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.lst = Listener("127.0.0.1", 0, self.tmp.name, quiet=True)
        self.thread = threading.Thread(target=self.lst.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.lst.shutdown()
        self.thread.join(3)
        self.tmp.cleanup()

    def send(self, *lines, close=True):
        s = socket.create_connection(("127.0.0.1", self.lst.port), timeout=3)
        for ln in lines:
            s.sendall(ln if isinstance(ln, bytes) else (ln + "\n").encode())
        if close:
            s.close()
        return s

    def wait_for(self, path, n, timeout=3.0):
        end = time.time() + timeout
        while time.time() < end:
            if os.path.exists(path):
                with open(path, encoding="utf-8") as f:
                    rows = [json.loads(x) for x in f if x.strip()]
                if len(rows) >= n:
                    return rows
            time.sleep(0.02)
        self.fail(f"expected {n} rows in {path}")

    def latest(self):
        return os.path.join(self.tmp.name, "latest.jsonl")

    def test_json_lines_are_stored_with_receive_time_and_peer(self):
        self.send('{"t":1,"type":"hello","client":"x"}', '{"t":2,"type":"sample","dbm":-63.5}')
        rows = self.wait_for(self.latest(), 2)
        self.assertEqual(["hello", "sample"], [r["type"] for r in rows])
        self.assertEqual(-63.5, rows[1]["dbm"])
        self.assertTrue(all(isinstance(r["rx"], int) and r["peer"] == "127.0.0.1" for r in rows))

    def test_plain_text_and_bad_json_are_wrapped_not_lost(self):
        self.send("just some text", "{broken", "[1,2,3]")
        rows = self.wait_for(self.latest(), 3)
        self.assertEqual(["raw"] * 3, [r["type"] for r in rows])
        self.assertEqual("just some text", rows[0]["line"])
        self.assertEqual("[1,2,3]", rows[2]["line"])

    def test_messages_split_across_packets_are_reassembled(self):
        s = self.send(b'{"type":"sam', b'ple","n":1}\n{"type":"b"', b',"n":2}\n', close=False)
        time.sleep(0.2)
        s.close()
        rows = self.wait_for(self.latest(), 2)
        self.assertEqual([1, 2], [r["n"] for r in rows])

    def test_each_connection_gets_its_own_file_and_latest_follows(self):
        self.send('{"type":"one"}')
        self.wait_for(self.latest(), 1)
        time.sleep(1.1)                                       # file names are stamped to the second
        self.send('{"type":"two"}')
        end = time.time() + 3
        while time.time() < end:
            rows = self.wait_for(self.latest(), 1)
            if rows[0]["type"] == "two":
                break
            time.sleep(0.05)
        self.assertEqual("two", rows[0]["type"])
        files = [f for f in os.listdir(self.tmp.name) if f.endswith(".jsonl") and f != "latest.jsonl"]
        self.assertEqual(2, len(files), files)

    def test_many_messages_and_two_clients_at_once(self):
        a = self.send(*[json.dumps({"type": "a", "i": i}) for i in range(300)], close=False)
        b = self.send(*[json.dumps({"type": "b", "i": i}) for i in range(300)], close=False)
        time.sleep(0.5)
        a.close()
        b.close()
        end = time.time() + 5
        counts = {}
        while time.time() < end:
            counts = {}
            for f in os.listdir(self.tmp.name):
                if f.endswith(".jsonl") and f != "latest.jsonl":
                    with open(os.path.join(self.tmp.name, f), encoding="utf-8") as fh:
                        rows = [json.loads(x) for x in fh if x.strip()]
                    if rows:
                        counts[rows[0]["type"]] = len(rows)
            if counts.get("a") == 300 and counts.get("b") == 300:
                break
            time.sleep(0.05)
        self.assertEqual({"a": 300, "b": 300}, counts)


if __name__ == "__main__":
    unittest.main()
