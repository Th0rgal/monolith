"""Offline regression tests for desktop Relay. No clipboard or personal media access."""
import base64
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import unittest
from unittest.mock import patch
import wave

from relay_daemon.server import RelayDaemonApp
from relay_daemon.voice import transcribe, waveform


class Features(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        env = patch.dict(os.environ, RELAY_DATA_DIR=tmp.name, ORB_STATE_DIR=tmp.name, RELAY_VOICE_LANGUAGE="fr")
        env.start()
        self.addCleanup(env.stop)
        self.app = RelayDaemonApp(db_path=self.root / "test.db", token="test")
        self.addCleanup(self.app.previews.cleanup)
        self.addCleanup(self.app.stop)
        self.store = self.app.store
        self.store.ingest_remote_message(dict(msg_id="tg:42:11", channel="TG", chat_jid="tg:42",
                                              chat_name="A", text="🎤 Voice message", ts_unix=int(time.time())))

    def test_signal_linked_edit_keeps_original_author(self):
        def ingest(stamp, text, mine=False, target=0):
            mid = f"sg:42:{stamp}" + (f":edit:{stamp // 1000}" if target else "")
            return self.store.ingest_remote_message(dict(
                msg_id=mid, channel="SG", chat_jid="group:42", chat_name="Group",
                sender="Member", text=text, from_me=mine, ts_unix=stamp // 1000,
                edited_target_ts=target,
            ))

        ingest(1770000000806, "original", True)
        ingest(1770000001111, "nearby")
        self.assertTrue(ingest(1770000038113, "updated", target=1770000000))
        self.assertFalse(ingest(1770000038113, "updated", target=1770000000))
        self.assertFalse(ingest(1770000040113, "missing", target=1770000002))
        ingest(1770000001222, "another", True)
        self.assertFalse(ingest(1770000041113, "ambiguous", target=1770000001))
        with self.store._connect() as conn:
            rows = conn.execute("SELECT body,is_outgoing FROM messages WHERE channel='SG' ORDER BY id")
            self.assertEqual([tuple(r) for r in rows], [("updated", 1), ("nearby", 0), ("another", 1)])

    def test_reaction_rejection_and_gateway_failure(self):
        engine = self.app.engine
        with patch.object(engine, "_http", return_value=(502, None, "error code: 502")) as http, \
                patch.object(self.store, "record_local_reaction") as record:
            for emoji in ("😂", "😮"):
                result = engine.send_reaction(message_id=1, emoji=emoji)
                self.assertIn("Choose another emoji", result["error"])
            http.assert_not_called()
            result = engine.send_reaction(message_id=1, emoji="🤣")
            self.assertIn("Telegram reaction unconfirmed", result["error"])
            http.assert_called_once()
            record.assert_not_called()

    def test_visible_snapshot_only_marks_displayed_ids_in_active_chat(self):
        for peer, number in [(42,12),(55,1)]:
            self.store.ingest_remote_message(dict(msg_id=f"tg:{peer}:{number}", channel="TG",
                chat_jid=f"tg:{peer}", chat_name=str(peer), text="new", ts_unix=int(time.time())))
        self.app.handle_rpc(dict(op="snapshot", active_contact_id=1, visible_ids=[1,3]))
        self.assertEqual(dict(self.store.read_sync_rows()),
                         {"tg:42:11":True, "tg:42:12":False, "tg:55:1":False})

    def test_notification_click(self):
        engine = self.app.engine
        self.store.ingest_remote_message(dict(msg_id="tg:55:1", channel="TG", chat_jid="tg:55",
                                              chat_name="Group B", text="Hello", ts_unix=int(time.time())))
        req = dict(op="snapshot", active_contact_id=1, consume_notification=True)
        with patch("subprocess.run") as action, patch.object(engine, "_raise_relay") as focus:
            action.return_value.returncode = 0
            action.return_value.stdout = ""
            engine._wait_for_notification([], 2, 2)
            focus.assert_not_called()
            self.assertNotIn("notification_message_id", self.app.handle_rpc(req))
            action.return_value.stdout = "default\n"
            engine._wait_for_notification([], 2, 2)
            focus.assert_called_once()
            self.assertNotIn("notification_message_id", self.app.handle_rpc(dict(op="snapshot")))
            response = self.app.handle_rpc(req)
            self.assertEqual(response["active_contact_id"], 2)
            self.assertEqual(response["notification_message_id"], 2)
            self.assertTrue(response["messages"][0]["is_read_locally"])
            self.assertFalse(response["messages"][0].get("is_read_receipt_sent"))
            self.assertNotIn("notification_message_id", self.app.handle_rpc(req))

    def test_raise_existing_relay(self):
        with patch("shutil.which", return_value="hyprctl"), patch("subprocess.check_output",
                return_value=b'[{"class":"relay","address":"0x123"}]'), patch("subprocess.run") as run:
            self.app.engine._raise_relay()
            self.assertEqual(run.call_args.args[0][-1], 'hl.dsp.focus({window = hl.get_window("address:0x123")})')

    def test_edit(self):
        ts = int(time.time())
        self.store.ingest_remote_message(dict(msg_id="tg:42:12", channel="TG", chat_jid="tg:42",
                                              text="old", from_me=True, ts_unix=ts))
        self.store.ingest_remote_message(dict(msg_id="tg:42:13", channel="TG", chat_jid="tg:42",
                                              text="neighbor", from_me=True, ts_unix=ts))
        req = dict(op="edit", message_id=2, original="old", text="new")
        with patch.object(self.app.engine, "_http", return_value=(502, {}, "expired")) as post:
            for invalid in [dict(message_id=1), dict(text=" "), dict(original="stale"), dict(text="old")]:
                self.assertFalse(self.app.handle_rpc({**req, **invalid})["ok"])
            post.assert_not_called()
            self.assertFalse(self.app.handle_rpc(req)["ok"])
            self.assertEqual(self.store.reaction_target(2)["body"], "old")
            post.return_value = (200, {"ok": True, "ts": ts}, "")
            self.assertTrue(self.app.handle_rpc(req)["ok"])
            self.assertEqual(post.call_args.kwargs["payload"]["target_msg_id"], "tg:42:12")
            self.assertEqual(self.store.reaction_target(2)["body"], "new")
            event = dict(msg_id="relay-edit:1:tg:out:12", channel="TG", chat_jid="tg:42",
                         text="updated", from_me=True, ts_unix=ts+1, edited_target_ts=ts,
                         edited_target_id="tg:out:12")
            self.assertTrue(self.store.ingest_remote_message(event))
            self.assertFalse(self.store.ingest_remote_message(event))
            self.assertEqual(self.store.reaction_target(2)["body"], "updated")
            self.assertEqual(self.store.reaction_target(3)["body"], "neighbor")
            rows = self.store.get_snapshot(active_contact_id=1)["messages"]
            self.assertEqual([m["can_edit"] for m in rows], [False, True, True])

    def test_sms_inbox(self):
        now = int(time.time())
        def incoming(i, body, age=0):
            phone = f"+1555555010{i}"
            self.store.ingest_remote_message(dict(msg_id=f"sms:test:{i}", channel="SMS",
                chat_jid=phone, chat_name=phone, text=body, ts_unix=now-age))
            return next(c for c in self.store.get_snapshot()["contacts"] if c["last_body"] == body)

        alert = incoming(1, "Your verification code is 123456")
        self.assertTrue(alert["is_alert"] and alert["recent_sms"])
        stale = incoming(2, "Código 123-456", 1000)
        self.assertTrue(stale["is_alert"])
        self.assertFalse(stale["recent_sms"])
        self.assertFalse(incoming(3, "Meet at 1200")["is_alert"])
        self.app.handle_rpc(dict(op="select_contact", contact_id=alert["id"]))
        read = next(c for c in self.store.get_snapshot()["contacts"] if c["id"] == alert["id"])
        self.assertFalse(read["recent_sms"])
        self.assertTrue(read["is_alert"])

    def test_notification_preview(self):
        from relay_daemon.sync import notification_preview
        self.assertEqual(notification_preview("🖼 meanwhile"), "meanwhile")
        self.assertEqual(notification_preview("🖼️\nPhoto"), "Photo")
        self.assertEqual(notification_preview("📷"), "Photo")
        self.assertEqual(notification_preview("keep 🖼 inside"), "keep 🖼 inside")

    def test_mention_scope(self):
        members = {"members": [{"name": "Alice", "handle": "alice_s"}]}
        with patch.object(self.app.engine, "_http", return_value=(200, members, "")) as fetch:
            self.assertEqual(self.app.handle_rpc(dict(op="mentions", contact_id=1)), {"members": []})
            fetch.assert_not_called()
            self.store.ingest_remote_message(dict(msg_id="tg:1000000000042:1", channel="TG",
                                                  chat_jid="tg:1000000000042", chat_name="Team",
                                                  text="Hello", ts_unix=999))
            self.assertEqual(self.app.handle_rpc(dict(op="mentions", contact_id=2)), members)
            self.assertTrue(fetch.call_args.args[0].endswith("mentions?chat_jid=tg%3A1000000000042"))

    def test_signal_mention_scope_and_send(self):
        jid = "group:abc+/="
        self.store.ingest_remote_message(dict(msg_id="sg:1", channel="SG", chat_jid=jid,
                                              chat_name="Signal group", text="Hello", ts_unix=999))
        members = {"members": [{"name": "Alice", "handle": "Alice", "recipient": "a"}]}
        with patch.object(self.app.engine, "_http", return_value=(200, members, "")) as fetch:
            for channel in ("TG", "SMS", "WA"):
                self.assertEqual(self.app.handle_rpc(dict(op="mentions", contact_id=2, channel=channel)),
                                 {"members": []})
            fetch.assert_not_called()
            self.assertEqual(self.app.handle_rpc(dict(op="mentions", contact_id=2, channel="SG")), members)
            self.assertTrue(fetch.call_args.args[0].endswith("mentions?chat_jid=group%3Aabc%2B%2F%3D"))
            fetch.return_value = (200, {"ok": True, "msg_id": "123"}, "")
            tags = [{"start": 6, "handle": "Alice", "recipient": "a"}]
            result = self.app.handle_rpc(dict(op="send", channel="SG", contact_id=2, text="Salut @Alice",
                                              signal_mentions=tags))
            self.assertTrue(result["ok"])
            self.assertEqual(fetch.call_args.kwargs["payload"]["signal_mentions"], tags)

    def test_whatsapp_group_mention(self):
        jid = "123456789-123@g.us"
        self.store.ingest_remote_message(dict(msg_id="wa:g", channel="WA", chat_jid=jid,
                                              chat_name="Team WA", text="Hello", ts_unix=999))
        tags = [dict(handle="Sam", recipient="42@lid", start=2)]
        with patch.object(self.app.engine, "_http", return_value=(200, {"members": tags}, "")) as fetch:
            self.assertEqual(self.app.handle_rpc(dict(op="mentions", contact_id=2, channel="WA"))["members"], tags)
            self.assertTrue(fetch.call_args.args[0].endswith("123456789-123%40g.us"))
            fetch.return_value = (200, {"ok": True, "msg_id": "123"}, "")
            self.app.handle_rpc(dict(op="send", channel="WA", contact_id=2, text="👋 @Sam", mentions=tags))
            self.assertEqual(fetch.call_args.kwargs["payload"]["mentions"], tags)

    def test_call_rows_and_late_outgoing_redial(self):
        now = int(time.time())
        def event(key, offset, text, mine=False):
            return dict(channel="WA", chat_jid="12@lid", chat_name="Call test", text=text,
                        msg_id=key, ts_unix=now-3600+offset, from_me=mine)
        self.store.ingest_remote_message(event("ordinary", 0, "📞 Incoming voice call"))
        self.store.ingest_remote_message(event("wa:call:in", 1, "📞 Incoming voice call"))
        page = [event("wa:call:in", 1, "📞 Missed voice call"),
                event("wa:call:out", 2, "📹 Outgoing video call", True),
                event("wa:call:retry", 3, "📹 Outgoing video call", True)]
        engine = self.app.engine
        with patch.object(engine, "_http", return_value=(200, page, "")):
            self.assertEqual(engine._recover_late_whatsapp("test", now), 3)
            self.assertEqual(engine._recover_late_whatsapp("test", now+601), 0)
        rows = self.store.get_snapshot(active_contact_id=2)["messages"]
        self.assertEqual([r["is_call"] for r in rows], [False, True, True, True])
        self.assertEqual([r["is_outgoing"] for r in rows], [False, False, True, True])
        self.assertFalse(rows[0]["is_read_locally"])
        self.assertFalse(rows[0]["is_read_receipt_sent"])
        self.assertEqual(rows[1]["body"], "📞 Missed voice call")
        self.assertFalse(rows[2]["can_edit"])

    def test_late_whatsapp_and_redial(self):
        now = int(time.time())
        engine = self.app.engine
        self.store.set_meta("gateway_since_unix", str(now))
        def item(key, offset, text):
            return dict(channel="WA", chat_jid="12@lid", chat_name="A", text=text,
                        msg_id=key, ts_unix=now-3600+offset)
        page = [item("wa:call:a", 0, "📞 Incoming voice call"),
                item("wa:call:b", 4, "📞 Incoming voice call"),
                item("a", 9, "Hi"), item("b", 10, "Hi"),
                dict(item("group", 14, "group"), chat_jid="42@g.us"),
                dict(item("out", 15, "out"), from_me=True)]
        with patch.object(engine, "_http", return_value=(200, page, "")) as fetch:
            self.assertEqual(engine._recover_late_whatsapp("test", now), 4)
            self.assertEqual(engine._recover_late_whatsapp("test", now+5), 0)
            fetch.assert_called_once()
            self.assertEqual(engine._recover_late_whatsapp("test", now+601), 0)
        self.assertEqual(self.store.get_meta("gateway_since_unix"), str(now))

    def test_sent_receipt_survives_refresh_error(self):
        with patch.object(self.app.engine, "_http", return_value=(200, {"ok": True, "msg_id": "12"}, "")) as post, \
                patch.object(self.app.voice, "decorate", side_effect=RuntimeError("refresh failed")):
            receipt = self.app.handle_rpc(dict(op="send", channel="TG", contact_id=1, text="Hello"))
        post.assert_called_once()
        self.assertTrue(receipt["ok"])
        rows = self.store.get_snapshot(active_contact_id=1)["messages"]
        self.assertEqual([r["id"] for r in rows if r["body"] == "Hello"], [receipt["message_row_id"]])

    def test_typing_is_transient(self):
        def contact():
            return self.app.handle_rpc({"op": "snapshot"})["contacts"][0]
        before = contact()
        with patch("relay_daemon.server.time.monotonic", return_value=100) as now:
            with patch.object(self.app.engine, "_http", return_value=(200, {"TG": {"tg:42": 5000}}, "")):
                self.app._poll_typing()
            self.assertEqual(contact(), dict(before, typing="TG"))
            now.return_value = 105
            self.assertEqual(contact(), before)
            with patch.object(self.app.engine, "_http", return_value=(200, {"SG": {"tg:42": 5000}}, "")):
                self.app._poll_typing()
            self.assertEqual(contact(), before)

    def test_visibility(self):
        self.store.ingest_remote_message(dict(msg_id="tg:77:12", channel="TG", chat_jid="tg:77",
                                              chat_name="B", text="Hello", ts_unix=999))
        self.store.set_pinned(1, True)
        result = self.app.handle_rpc(dict(op="set_hidden", contact_id=1, hidden=True))
        self.assertEqual([c["id"] for c in result["contacts"]], [2, 1])
        self.assertTrue(result["contacts"][1]["is_hidden"])
        before = self.store.visibility()
        stamp = before["tg:tg:42"]
        self.store.visibility({"tg:tg:42": -stamp-1})
        self.store.visibility(before)
        restored = self.store.get_snapshot()["contacts"][0]
        self.assertEqual(restored["id"], 1)
        self.assertFalse(restored["is_hidden"])
        self.assertTrue(restored["is_pinned"])
        self.assertEqual(restored["unread_local"], 1)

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

    @unittest.skipUnless(shutil.which("ffmpeg"), "requires ffmpeg")
    def test_voice_record_review_send(self):
        def draft(action, **kw):
            return self.app.handle_rpc(dict(op="voice_draft", action=action, contact_id=1, **kw))

        with patch("subprocess.Popen") as record:
            record.return_value.poll.return_value = None
            start = draft("record")
            key = start["key"]
            self.assertEqual(record.call_args.args[0][:3], ["stdbuf", "-o0", "pw-record"])
            self.app.recorder.raw.write_bytes(bytes(32000))
            self.assertEqual(draft("status", key=key)["duration_ms"], 1000)
            self.assertFalse(draft("send", key="wrong")["ok"])
        ready = draft("stop", key=key)
        self.assertEqual(ready["duration_ms"], 1000)
        self.assertEqual(len(ready["waveform"]), 96)
        with patch.object(self.app.voice, "toggle") as play:
            draft("seek", key=key, position_ms=500)
            play.assert_called_once_with(self.app.recorder.note, False, 500)
        record.return_value.terminate.assert_called_once()
        note = self.app.recorder.note
        self.assertIn(b"OpusHead", note.read_bytes()[:128])
        with patch("relay_daemon.voice.transcribe", return_value="Hello") as transcript:
            self.assertEqual(draft("transcribe", key=key)["text"], "Hello")
            transcript.assert_called_once_with(note)
        with patch.object(self.app.engine, "_http") as http:
            http.return_value = (503, {}, "Offline")
            self.assertFalse(draft("send", key=key, channel="TG", caption="Hi")["ok"])
            self.assertTrue(note.exists())
            http.return_value = (200, {"ok": True, "msg_id": "123", "chat_jid": "tg:42"}, "")
            result = draft("send", key=key, channel="TG", caption="Edited")
            self.assertTrue(result["ok"], result)
            payload = http.call_args.kwargs["payload"]
            self.assertEqual((payload["voice_seconds"], payload["caption"]), (1, "Edited"))
            self.assertFalse(note.exists())
            self.assertFalse(draft("send", key=key, channel="TG")["ok"])
            self.assertEqual(http.call_count, 2)
            attachment = self.root / "media" / f"voice_{result['message_row_id']}.audio"
            self.assertTrue(attachment.exists())
            snap = self.app.handle_rpc(dict(op="snapshot", active_contact_id=1))
            msg = next(m for m in snap["messages"] if m["id"] == result["message_row_id"])
            self.assertEqual(msg["transcript"], "Edited")

    def test_live_voice_waveform(self):
        def draft(action, **kw):
            return self.app.handle_rpc(dict(op="voice_draft", action=action, contact_id=1, **kw))

        with patch("subprocess.Popen") as record, patch("relay_daemon.voice.transcribe") as transcript:
            record.return_value.poll.return_value = None
            key = draft("record")["key"]
            raw = self.app.recorder.raw
            self.assertEqual(draft("status", key=key)["waveform"], [])
            raw.write_bytes(bytes(1280) + b"\x00\x10" * 640 + b"\x00")
            first = draft("status", key=key)
            self.assertEqual(first["duration_ms"], 80)
            self.assertEqual(first["waveform"], [0, 50])
            self.assertEqual(draft("status", key=key), first)
            self.assertNotIn("waveform", draft("status", key="wrong"))
            with raw.open("ab") as out:
                out.write(b"\x80" + bytes(1278) + bytes(1280 * 191))
            self.assertEqual(draft("status", key=key)["waveform"], [100] + [0] * 191)
            draft("discard", key=key)
            self.assertFalse(raw.exists())
            new = draft("record")["key"]
            self.assertEqual(draft("status", key=new)["waveform"], [])
            draft("discard", key=new)
            transcript.assert_not_called()

    def test_voice_followup(self):
        engine = self.app.engine
        with patch.object(engine, "send_media") as audio, patch.object(engine, "send_message") as text:
            audio.return_value = {"ok": False}
            engine.send_voice(1, "WA", Path("test.ogg"), 1500, "Hi")
            text.assert_not_called()
            audio.return_value = {"ok": True, "target": "abc"}
            text.return_value = {"ok": False}
            result = engine.send_voice(1, "WA", Path("test.ogg"), 1500, "Hi")
            self.assertTrue(result["ok"] and result["keep_text"])
            self.assertEqual(audio.call_args.kwargs["caption"], "")
            text.assert_called_once_with(contact_id=1, channel="WA", text="Hi", to_target="abc")
            text.reset_mock()
            engine.send_voice(1, "SG", Path("test.ogg"), 1500, "Hi")
            self.assertEqual(audio.call_args.kwargs["caption"], "Hi")
            engine.send_voice(1, "WA", Path("test.ogg"), 1500, "")
            text.assert_not_called()
            engine.send_voice(1, "TG", Path("test.ogg"), 1500, "a" * 1025)
            text.assert_called_once()

    def test_sent_originals(self):
        from PIL import Image
        photo = self.root / "sample.png"
        Image.new("RGB", (480, 360), "blue").save(photo)
        video = self.root / "sample.mp4"
        video.write_bytes(b"clip")
        engine = self.app.engine
        for path in (photo, video):
            with patch.object(engine, "_http", return_value=(200, {"ok": True, "msg_id": path.name}, "")):
                result = engine.send_media(contact_id=1, channel="TG", file_path=str(path), caption="caption")
            self.assertTrue(result["ok"])
            messages = self.store.get_snapshot(active_contact_id=1)["messages"]
            cached = Path(next(m["media_path"] for m in messages if m["id"] == result["message_row_id"]))
            original = cached.with_suffix(".orig.png") if path == photo else cached
            self.assertEqual(original.read_bytes(), path.read_bytes())

    def test_whatsapp_document_caption_stays_out_of_filename(self):
        ts = int(time.time())
        body = "[Document] Ticket.pdf\nGate 2\nSee you there!"
        jid = "123456789@s.whatsapp.net"
        self.store.ingest_remote_message(dict(msg_id="ticket", channel="WA", chat_jid=jid,
                                              text=body, ts_unix=ts))
        item = dict(msg_id="ticket", chat_jid=jid, state="available", mime="application/pdf", ts_unix=ts)
        engine = self.app.engine
        with patch("relay_daemon.sync.curl_json", return_value=(200, [item], "")) as listing, \
                patch.object(engine, "_http_bytes", return_value=b"%PDF"):
            engine._http = listing
            engine._sync_media_thumbnails("test")
        files = list((self.root / "media").glob("doc_*"))
        self.assertEqual(len(files), 1)
        self.assertRegex(files[0].name, r"^doc_\d+_Ticket\.pdf$")
        messages = self.store.get_snapshot(active_contact_id=2)["messages"]
        self.assertEqual([(m["body"], m["media_path"]) for m in messages], [(body, str(files[0]))])

    def test_signal_caption_without_media_marker(self):
        from PIL import Image
        ts = int(time.time())
        for n in range(3):
            self.store.ingest_remote_message(dict(
                msg_id=f"sg:+123456789:{ts}00{n}", channel="SG", chat_jid="+123456789",
                chat_name="B", text=f"Caption {n}", ts_unix=ts))
        image = io.BytesIO()
        Image.new("RGB", (520, 360), "blue").save(image, format="JPEG")
        items = [dict(msg_id=f"sg_123456789_{ts}00{n}", state="available", mime=mime, ts_unix=ts)
                 for n, mime in [(1, "image/jpeg"), (2, "image/jpeg; x-relay-kind=video")]]
        engine = self.app.engine
        with patch("relay_daemon.sync.curl_json", return_value=(200, items, "")) as listing, \
                patch.object(engine, "_http_bytes", return_value=image.getvalue()) as download, \
                patch.object(self.store, "list_messages_needing_media", return_value=[]):
            engine._http = listing
            engine._sync_media_thumbnails("test")
            engine._next_signal_scan = 0
            engine._sync_media_thumbnails("test")
            download.assert_called_once()
            self.assertTrue(download.call_args.args[0].endswith(f"/sg_123456789_{ts}001/bytes"))
        rows = self.store.pending_signal_messages(0)
        self.assertEqual(sorted(m["body"] for m in rows), ["Caption 0", "Caption 2"])
        self.assertEqual((self.root / "media/msg_3.orig.jpg").read_bytes(), image.getvalue())

        msg = next(m for m in self.store.get_snapshot(active_contact_id=2)["messages"]
                   if m["body"] == "Caption 1")
        self.assertEqual((msg["media_w"], msg["media_h"]), (260, 180))
        self.assertEqual(Path(msg["media_path"]).stat().st_size, 4 + 416 * 288 * 4)

    def test_image_preview_resolution(self):
        import struct
        from PIL import Image
        from relay_daemon.sync import _image_preview
        for size, texture, layout in [((832, 576), (416, 288), (260, 180)),
                                      ((660, 484), (393, 288), (245, 180)),
                                      ((400, 800), (144, 288), (90, 180)),
                                      ((25, 16), (25, 16), (25, 16))]:
            path = self.root / "sample.png"
            Image.new("RGBA", size, (255, 0, 0, 128)).save(path)
            blob, w, h = _image_preview(path.read_bytes())
            self.assertEqual((w, h), layout)
            self.assertEqual(struct.unpack("<HH", blob[:4]), texture)
            self.assertEqual(blob[4:8], bytes((128, 0, 0, 128)))
            self.assertEqual(Path(self.app._attachment(str(path))["preview"]).read_bytes(), blob)

    def test_upgrade_preview_from_original(self):
        from PIL import Image
        from relay_daemon.sync import _encode_premul_rgba, _image_preview, _upgrade_previews
        orig = self.root / "msg_1.orig.png"
        Image.new("RGB", (832, 576), "blue").save(orig)
        raw = orig.read_bytes()
        old = _encode_premul_rgba(raw, 260, 180)[0]
        preview = self.root / "msg_1.rgba"
        preview.write_bytes(old)
        other = self.root / "msg_2.rgba"
        other.write_bytes(old)
        (self.root / "msg_2.orig.jpg").write_bytes(b"broken")
        list(_upgrade_previews(self.root))
        self.assertEqual(preview.read_bytes(), _image_preview(raw)[0])
        self.assertEqual(orig.read_bytes(), raw)
        self.assertEqual(other.read_bytes(), old)

    def test_late_view_once_preview(self):
        from PIL import Image
        from relay_daemon.sync import notification_preview
        body = "① View-once media · Preview unavailable"
        self.assertEqual(notification_preview(body), "View-once media")
        ts = int(time.time())
        for mid in ("first", "second"):
            self.assertTrue(self.store.ingest_remote_message(dict(
                msg_id=mid, channel="WA", chat_jid="123456789@s.whatsapp.net",
                text=body, ts_unix=ts)))
        image = io.BytesIO()
        Image.new("RGB", (520, 360), "blue").save(image, format="PNG")
        engine = self.app.engine
        def fetch(url, *args, **kwargs):
            if url.endswith("/first/bytes") and ready:
                return image.getvalue()
            return None
        ready = False
        with patch.object(engine, "_http_bytes", side_effect=fetch) as download:
            engine._sync_media_thumbnails("test")
            ready = True
            download.reset_mock()
            engine._sync_media_thumbnails("test")
            download.assert_not_called()
            engine._media_retry.clear()
            engine._sync_media_thumbnails("test")
        pending = self.store.list_messages_needing_media()
        self.assertEqual([m["remote_msg_id"] for m in pending if m["channel"] == "WA"], ["second"])
        previews = list((self.root / "media").glob("*.rgba"))
        self.assertEqual(len(previews), 1)
        self.assertEqual(previews[0].stat().st_size, 4 + 260 * 180 * 4)
        self.assertFalse(list((self.root / "media").glob("*.orig.*")))

    def test_video_preview(self):
        from relay_daemon.store import RelayDesktopStore
        self.store.ingest_remote_message(dict(msg_id="tg:42:12", channel="TG", chat_jid="tg:42",
                                              chat_name="A", text="🎥 Video", ts_unix=int(time.time())))
        jpeg = b"\xff\xd8\xffpreview"
        with patch.object(self.app.engine, "_http_bytes", return_value=jpeg):
            self.app.engine._sync_media_thumbnails("test")

        def video(store):
            return next(m for m in store.get_snapshot(active_contact_id=1)["messages"] if "🎥" in m["body"])

        msg = video(self.store)
        self.assertTrue(msg["media_path"].endswith(".preview.jpg"))
        legacy = self.root / "media" / f"msg_{msg['id']}.mp4"
        legacy.write_bytes(b"RIFF1234WEBP")
        self.store.set_message_media(msg["id"], str(legacy), 0, 0)
        repaired = Path(video(RelayDesktopStore(self.store.db_path))["media_path"])
        self.assertEqual(repaired.suffix, ".webp")
        self.app.engine._save_video(msg["id"], b"real clip")
        self.assertEqual(repaired.read_bytes(), b"RIFF1234WEBP")
        self.assertEqual(legacy.read_bytes(), b"real clip")

    def test_video(self):
        self.store.ingest_remote_message(dict(msg_id="tg:42:12", channel="TG", chat_jid="tg:42",
                                              chat_name="A", text="🎥 Video", ts_unix=int(time.time())))
        with patch.object(self.app.engine, "_http_bytes", side_effect=lambda url, *a, **kw: url.encode()):
            self.app.engine._sync_media_thumbnails("test")
        msg = next(m for m in self.store.get_snapshot(active_contact_id=1)["messages"] if "🎥" in m["body"])
        video = Path(msg["media_path"])
        self.assertEqual(video.suffix, ".mp4")
        self.assertTrue(video.read_bytes().endswith(b"/items/tg_42_12/bytes"))

    def test_voice(self):
        with patch.object(self.app.engine, "_http_bytes", return_value=b"test") as download:
            self.app.engine._sync_media_thumbnails("test")
            self.assertTrue(download.call_args.args[0].endswith("/items/tg_42_11/bytes"))
        voice = self.app.voice
        with patch.object(voice.scanner, "submit"):
            msg = self.app.handle_rpc(dict(op="snapshot"))["messages"][0]
        self.assertTrue(msg["voice"])
        path = Path(msg["media_path"])
        voice.waves[path] = (12000, [0, 100])
        voice.transcripts[path] = "Bonjour"
        with patch("subprocess.Popen") as player, patch.object(voice, "_observe"), \
                patch.object(voice, "_command") as command:
            player.return_value.poll.return_value = None
            def action(op, **kwargs):
                req = dict(op=op, contact_id=1, message_id=msg["id"], **kwargs)
                return self.app.handle_rpc(req)["messages"][0]
            self.assertTrue(action("play_voice")["playing"])
            self.assertFalse(action("play_voice")["playing"])
            command.assert_called_with("set_property", "pause", True)
            paused = action("seek_voice", position_ms=5000)
            command.assert_called_with("seek", 5.0, "absolute+exact")
            self.assertFalse(paused["playing"])
            self.assertEqual(paused["position_ms"], 5000)
            self.assertEqual(action("transcribe")["transcript"], "Bonjour")
            self.assertEqual(action("transcribe")["transcript"], "")
            self.assertTrue(action("play_voice")["playing"])
            command.assert_called_with("set_property", "pause", False)
            player.assert_called_once()
            player.return_value.terminate.assert_not_called()
            player.return_value.poll.return_value = 0
            player.return_value.returncode = 0
            ended = self.app.handle_rpc(dict(op="snapshot"))["messages"][0]
            self.assertFalse(ended["playing"])
            self.assertEqual(ended["position_ms"], 0)

    @unittest.skipUnless(shutil.which("ffmpeg"), "requires ffmpeg")
    def test_waveform(self):
        path = self.root / "note.wav"
        with wave.open(str(path), "wb") as wav:
            wav.setparams((1, 2, 4000, 0, "NONE", "NONE"))
            wav.writeframes(bytes(4000) + b"\x00\x40" * 2000)
        duration, peaks = waveform(path)
        self.assertEqual(duration, 1000)
        self.assertEqual(peaks, [0] * 48 + [100] * 48)

    @unittest.skipUnless(shutil.which("ffmpeg"), "requires ffmpeg")
    def test_orb(self):
        (self.root / "connection.json").write_text(json.dumps(dict(api_url="https://orb.invalid", token="test")))
        path = self.root / "clip.ogg"
        subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=duration=0.25",
                        "-c:a", "libopus", str(path)], check=True)
        subprocess.run(["mpv", "--no-config", "--no-video", "--no-terminal", "--load-scripts=no",
                        "--load-unsafe-playlists=no", "--ao=null", "--", str(path)], check=True)
        with patch("urllib.request.build_opener") as client:
            client.return_value.open.return_value = io.BytesIO(b'{"text":"Bonjour"}')
            self.assertEqual(transcribe(path), "Bonjour")
            request = client.return_value.open.call_args.args[0]
            self.assertEqual(request.full_url, "https://orb.invalid/api/voice/transcribe?language=fr&provider=auto&archive=0")
            with wave.open(io.BytesIO(request.data)) as wav:
                self.assertEqual((wav.getframerate(), wav.getnchannels(), wav.getsampwidth()), (16000, 1, 2))
