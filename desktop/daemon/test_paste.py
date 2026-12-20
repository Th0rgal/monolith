"""Offline clipboard tests using synthetic Wayland offers."""
import base64
import io
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from relay_daemon.server import RelayDaemonApp


class PasteTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.app = RelayDaemonApp(db_path=self.root / "test.db", token="test")
        self.addCleanup(self.app.previews.cleanup)
        self.addCleanup(self.app.stop)

    def paste(self, mime, body, slots=3):
        def fake(args, stdout, **kwargs):
            stdout.write(mime if "--list-types" in args else body)
        with patch("subprocess.run", side_effect=fake):
            return self.app.handle_rpc(dict(op="paste", slots=slots))

    def test_paste(self):
        file = self.root / "a b.txt"
        file.write_text("test")
        uri = file.as_uri().encode() + b"\r\n"
        self.assertEqual(self.paste(b"text/uri-list", uri)["files"][0]["file_path"], str(file))
        self.assertFalse(self.paste(b"text/uri-list", uri, 0)["ok"])
        self.assertFalse(self.paste(b"text/uri-list", b"file://remote/data")["ok"])
        self.assertEqual(self.paste(b"text/plain", b"plain\n", 0)["text"], "plain\n")
        from PIL import Image
        data = io.BytesIO()
        Image.new("RGB", (10, 10)).save(data, "PNG")
        image = self.paste(b"text/plain\nimage/png", data.getvalue())["files"][0]
        self.assertEqual(Path(image["file_path"]).read_bytes(), data.getvalue())
        self.assertTrue(Path(image["preview"]).is_file())

    def test_browser_paste(self):
        from PIL import Image
        data = io.BytesIO()
        Image.new("RGB", (8, 10), "green").save(data, "PNG")
        png = data.getvalue()
        html = b'<img src="data:image/png;base64,' + base64.b64encode(png) + b'">'
        offered = {"text/uri-list": b"https://example.org/a.png", "text/html": html,
                   "text/plain": b"caption", "image/png": png}

        def read(args, stdout, **kwargs):
            stdout.write("\n".join(offered).encode() if "--list-types" in args else offered[args[-1]])

        with patch("subprocess.run", side_effect=read):
            direct = self.app.handle_rpc({"op": "paste"})
            self.assertEqual(len(direct["files"]), 1)
            self.assertEqual(Path(direct["files"][0]["file_path"]).read_bytes(), png)
            self.assertNotIn("text", direct)
            del offered["image/png"]
            offered["text/html"] = html * 2
            self.assertFalse(self.app.handle_rpc({"op": "paste", "slots": 1})["ok"])
            embedded = self.app.handle_rpc({"op": "paste", "slots": 2})
            self.assertEqual(embedded["text"], "caption")
            self.assertEqual(len(embedded["files"]), 2)
            for image in embedded["files"]:
                self.assertEqual(Path(image["file_path"]).read_bytes(), png)
                self.assertTrue(Path(image["preview"]).is_file())

    def test_paste_image_limits(self):
        self.assertFalse(self.paste(b"image/png", b"test", 0)["ok"])
        self.assertFalse(self.paste(b"image/png", b"")["ok"])
        large = self.paste(b"image/png", bytes(15 * 1024 * 1024 + 1))
        self.assertIn("15 MB", large["error"])
