import tempfile
import unittest
from pathlib import Path

from relay_daemon.store import RelayDesktopStore


class SignalTitles(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "relay.db"
        self.store = RelayDesktopStore(self.path)

    def message(self, n, peer=1, title="null", sender="Thomas", outgoing=False):
        self.store.ingest_remote_message(dict(
            channel="SG", chat_jid=f"aa000000-0000-0000-0000-{peer:012d}",
            chat_name=title, sender=sender, from_me=outgoing,
            text=f"message {n}", ts_unix=1700000000 + n, msg_id=f"sg:{n}",
        ))

    def names(self):
        with self.store._connect() as db:
            return [tuple(row) for row in db.execute(
                "SELECT display_name,raw_title FROM contacts JOIN identities "
                "ON contacts.id=identities.contact_id ORDER BY contacts.id"
            )]

    def test_incoming_namesake_is_not_self_or_another_peer(self):
        self.message(1, title=" NULL ")
        self.message(2, peer=2, title=None)
        self.assertEqual(self.names(), [("Thomas", "Thomas")] * 2)
        self.assertEqual(len(self.store.get_snapshot()["contacts"]), 2)

    def test_outgoing_first_and_later_real_name(self):
        self.message(1, outgoing=True)
        self.assertNotIn(self.names()[0][0], ("null", "Thomas"))
        self.message(2)
        self.assertEqual(self.names(), [("Thomas", "Thomas")])
        self.message(3, title="null", outgoing=True)
        self.assertEqual(self.names(), [("Thomas", "Thomas")])

    def test_repair_uses_only_unambiguous_incoming_names(self):
        self.message(1, sender="Pat")
        self.message(2, outgoing=True)
        self.message(3, peer=2, sender="Sam")
        self.message(4, peer=2, sender="Lee")
        with self.store._connect() as db:
            db.execute("UPDATE contacts SET display_name='null'")
            db.execute("UPDATE identities SET raw_title='null'")
        for _ in range(2):
            self.store = RelayDesktopStore(self.path)
            self.assertEqual(self.names(), [("Pat", "Pat"), ("null", "null")])
