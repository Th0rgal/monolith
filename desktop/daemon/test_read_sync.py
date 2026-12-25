"""Offline inbox synchronization, with no live gateway or provider calls."""
import tempfile
import time
import unittest
from pathlib import Path

from relay_daemon.store import RelayDesktopStore
from relay_daemon.sync import RelaySyncEngine


class ReadSync(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "relay.db"
        self.store = RelayDesktopStore(self.path)
        self.now = int(time.time())
        self.insert(10)
        self.cid = self.store.get_snapshot()["contacts"][0]["id"]

    def insert(self, number, age=0):
        self.store.ingest_remote_message(dict(msg_id=f"tg:42:{number}", channel="TG",
            chat_jid="tg:42", chat_name="A", text=f"Text {number}", ts_unix=self.now-age))

    def test_retry_and_same_second_arrival(self):
        self.insert(9, 90000)
        self.store.mark_read_locally(self.cid)
        self.insert(11)
        engine = RelaySyncEngine(self.store, http_fn=lambda *a, **k: (503, None, "offline"))
        engine._sync_reads("test")
        reopened = RelayDesktopStore(self.path)
        self.assertEqual(reopened.read_sync_rows(), [("tg:42:10", True), ("tg:42:11", False)])

        def exchange(url, **kw):
            self.assertTrue(url.endswith("/api/relay/reads"))
            self.assertEqual(kw["payload"], {"read":["tg:42:10"], "check":["tg:42:11"]})
            self.insert(12)
            return 200, {"read":["tg:42:11", "tg:42:12"]}, ""
        RelaySyncEngine(reopened, http_fn=exchange)._sync_reads("test")
        self.assertEqual(reopened.read_sync_rows(), [("tg:42:12", False)])
        snap = reopened.get_snapshot(active_contact_id=self.cid)
        self.assertEqual(snap["contacts"][0]["unread_local"], 1)
        self.assertFalse(any(m["is_read_receipt_sent"] for m in snap["messages"] if m["body"] != "Text 9"))

    def test_import_never_publishes_or_acknowledges(self):
        before = self.store.generation
        self.store.apply_read_sync([], ["tg:42:10"])
        self.assertGreater(self.store.generation, before)
        self.assertEqual(self.store.read_sync_rows(), [])
        message = self.store.get_snapshot(active_contact_id=self.cid)["messages"][0]
        self.assertTrue(message["is_read_locally"])
        self.assertFalse(message["is_read_receipt_sent"])
