import tempfile
import unittest
from pathlib import Path

from relay_daemon.store import RelayDesktopStore


class TelegramTitles(unittest.TestCase):
    def test_rename_replay_and_history(self):
        with tempfile.TemporaryDirectory() as tmp:
            store = RelayDesktopStore(Path(tmp) / "test.db")
            msg = dict(msg_id="tg:100123456:1", channel="TG", chat_jid="tg:100123456",
                       sender="Member", chat_name="Old", text="Hello", ts_unix=1800000000)
            self.assertTrue(store.ingest_remote_message(msg))
            self.assertFalse(store.ingest_remote_message(dict(msg, chat_name="New")))
            store.ingest_remote_message(dict(msg, msg_id="tg:100123456:0", ts_unix=1799999999))
            with store._connect() as db:
                self.assertEqual([tuple(r) for r in db.execute(
                    "SELECT display_name,raw_title FROM contacts JOIN identities ON contacts.id=contact_id"
                )], [("New", "New")])
                db.execute("UPDATE contacts SET display_name='Custom'")
            store.ingest_remote_message(msg)
            with store._connect() as db:
                self.assertEqual(db.execute("SELECT display_name FROM contacts").fetchone()[0], "Custom")
