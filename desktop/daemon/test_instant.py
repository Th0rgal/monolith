"""Synthetic send-path tests. All transports are mocked, including after restarts."""
import os
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest.mock import patch

from relay_daemon.server import RelayDaemonApp


class InstantSend(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        env = patch.dict(os.environ, RELAY_DATA_DIR=tmp.name, RELAY_DISABLE_KDECONNECT="1")
        env.start()
        self.addCleanup(env.stop)
        self.calls = []
        self.restart()
        for i in range(2):
            self.app.store.record_local_outgoing(channel="TG", to_target=f"tg:{i+101}", body="test")

    def restart(self):
        if hasattr(self, "app"):
            self.app.wait_outbox()
            self.app.stop()
        self.app = RelayDaemonApp(db_path=self.root / "test.db", token="fake",
                                  gateway_url="http://127.0.0.1:1", background_poll_sec=0)
        self.app.engine._http = self.http

    def tearDown(self):
        self.app.wait_outbox()
        self.app.stop()

    def http(self, url, **kw):
        key = kw["payload"]["client_message_id"]
        self.calls.append(key)
        return 200, dict(ok=True, msg_id=key, client_message_id=key), ""

    def send(self, key, cid=1, **kwargs):
        req = dict(op="send", text="same", channel="TG", contact_id=cid, client_message_id=key)
        req.update(kwargs)
        return self.app.handle_rpc(req)

    def poll(self, revision=""):
        return self.app.handle_rpc(dict(op="snapshot", active_contact_id=1, revision=revision))

    def test_scoped_replay_and_identical(self):
        rev = self.poll()["revision"]
        self.assertTrue(self.poll(rev)["unchanged"])
        for n in range(40):
            result = self.send(f"synthetic-{n}")
            self.assertTrue(result["accepted"])
            self.assertNotIn("contacts", result)
            self.assertEqual(self.send(f"synthetic-{n}"), result)
        self.app.wait_outbox()
        delta = self.poll(rev)
        self.assertTrue(delta["scoped"])
        self.assertEqual(len(delta["contacts"]), 1)
        self.assertEqual(self.calls, [f"synthetic-{n}" for n in range(40)])
        self.assertEqual(len(delta["messages"]), 41)
        self.assertTrue(all(m["delivery_status"] == "sent" for m in delta["messages"]))
        self.restart()
        self.send("synthetic-10")
        self.assertEqual(len(self.calls), 40)

    def test_concurrent_sync_precedes_ack(self):
        ready, release = threading.Event(), threading.Event()
        def slow(url, **kw):
            if kw["payload"]["client_message_id"] == "synthetic-1":
                ready.set()
                release.wait(5)
            return self.http(url, **kw)
        self.app.engine._http = slow
        row = self.send("synthetic-1")["message_row_id"]
        self.assertTrue(ready.wait(2))
        self.send("synthetic-2")
        self.send("synthetic-3", 2)
        self.app.store.ingest_remote_message(dict(channel="TG",text="same",from_me=True,
            client_message_id="synthetic-1",msg_id="tg:out:synthetic-1",
            chat_jid="tg:101",ts_unix=int(time.time())))
        try:
            self.assertEqual(self.poll()["messages"][-2]["id"], row)
            self.assertEqual(self.poll()["messages"][-2]["delivery_status"], "sent")
        finally:
            release.set()
        self.app.wait_outbox()
        self.assertLess(self.calls.index("synthetic-1"), self.calls.index("synthetic-2"))
        self.assertEqual(len(self.poll()["messages"]), 3)

    def test_ambiguous_never_replayed_after_crash(self):
        with patch.object(self.app, "_wake"):
            self.send("synthetic-1")
        with self.app.store._connect() as db:
            db.execute("UPDATE dispatch SET state='inflight'")
        self.restart()
        self.assertEqual(self.poll()["messages"][-1]["delivery_status"], "unconfirmed")
        with patch.object(self.app.engine, "_http", return_value=(200, dict(ok=True,
                client_message_id="synthetic-1",msg_id="confirmed"), "")) as mock:
            self.app._recover()
            self.app.wait_outbox()
            self.assertEqual(mock.call_args.kwargs["method"], "GET")
        self.assertEqual(self.poll()["messages"][-1]["delivery_status"], "sent")

    def test_offline_restart_and_media(self):
        with patch.object(self.app.engine, "_http", return_value=(0,None,"curl: (7) offline")):
            self.send("synthetic-1")
            self.app.wait_outbox()
        self.assertEqual(self.poll()["messages"][-1]["delivery_status"], "queued")
        path = self.root/"draft.pdf"
        path.write_bytes(b"synthetic")
        self.send("synthetic-2", op="send_media",file_path=str(path),caption="caption")
        self.app.wait_outbox()
        path.rename(self.root/"moved.pdf")
        self.restart()
        with self.app.store._connect() as db:
            db.execute("UPDATE dispatch SET next_attempt=0")
        self.app._recover()
        self.app.wait_outbox()
        self.assertEqual(self.calls, ["synthetic-1","synthetic-2"])
        self.assertEqual(self.poll()["messages"][-1]["delivery_status"], "sent")

    def test_sms_ambiguous_stays_on_first_transport(self):
        self.send("synthetic-sms", channel="SMS")
        engine = self.app.engine
        with patch.object(engine, "_http", return_value=(0,None,"timeout")) as transport:
            for _ in range(2):
                engine.drain_pending_sms_outbox(peer_info={"url":"http://127.0.0.1:1","sms_ready":True})
        self.assertEqual(transport.call_count,1)
        self.assertEqual(self.poll()["messages"][-1]["delivery_status"], "unconfirmed")

    def test_lost_receipt_does_not_block_or_resend(self):
        def simulate(url, **kw):
            if kw["payload"]["client_message_id"] == "synthetic-1":
                self.calls.append("lost")
                return 0,None,"timeout"
            return self.http(url, **kw)
        self.app.engine._http = simulate
        self.send("synthetic-1")
        self.send("synthetic-2")
        self.app.wait_outbox()
        self.assertEqual(self.calls, ["lost","synthetic-2"])
        self.assertEqual([m["delivery_status"] for m in self.poll()["messages"][-2:]], ["unconfirmed","sent"])
        self.assertFalse(self.send("synthetic-1", text="different")["ok"])
