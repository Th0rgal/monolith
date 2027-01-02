import io
import os
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch

from PIL import Image
from relay_daemon.server import RelayDaemonApp


class WhatsAppVideo(unittest.TestCase):
    def test_exact_media_ids_without_archive_page(self):
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, RELAY_DATA_DIR=tmp, ORB_STATE_DIR=tmp):
            app = RelayDaemonApp(db_path=Path(tmp) / "test.db", token="test")
            try:
                now = int(time.time())
                for mid, text in [("one", "[Video]"), ("two", "[Video]"),
                                  ("three", "① View-once media · Preview unavailable")]:
                    app.store.ingest_remote_message(dict(msg_id=mid, channel="WA", text=text,
                        chat_jid="123456789@s.whatsapp.net", ts_unix=now))
                img = io.BytesIO()
                Image.new("RGB", (50, 40)).save(img, format="JPEG")
                bodies = {"one": img.getvalue(), "two": b"0000ftypisom", "three": b"0000ftypmp42"}
                with patch.object(app.engine, "_http_bytes",
                                  side_effect=lambda url, *a, **k: bodies[url.split("/")[-2]]):
                    app.engine._sync_media_thumbnails("test")
                with app.store._connect() as db:
                    paths = dict(db.execute("SELECT remote_msg_id,media_path FROM messages"))
                self.assertTrue(paths["one"].endswith(".poster.rgba"))
                for mid in ("two", "three"):
                    self.assertTrue(paths[mid].endswith(".mp4"))
                    self.assertEqual(Path(paths[mid]).read_bytes(), bodies[mid])
            finally:
                app.stop()
                app.previews.cleanup()
