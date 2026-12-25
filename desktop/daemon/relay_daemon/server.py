"""AF_UNIX JSON-line RPC server (`relay-locald`) for zero-GTK `RelayDesktop` (`LeanUI.Kit`)."""

from __future__ import annotations

import argparse
import re
import mimetypes
import shutil
import hashlib
import base64
from html.parser import HTMLParser
import json
import os
import signal
import socket
import socketserver
import subprocess
import urllib.parse
import sys
import tempfile
import threading
import time
from pathlib import Path
from typing import Any, Optional

from .voice import VoiceNotes, VoiceRecorder
from .store import RelayDesktopStore, default_data_dir
from .sync import RelaySyncEngine, _image_preview
from .portal import portal_open_file, portal_save_file


_IMAGE_TYPES = ("image/png", "image/jpeg", "image/webp", "image/gif")


class _EmbeddedImages(HTMLParser):
    """Read inline bytes only. Never fetch URLs or open paths from markup."""

    def __init__(self) -> None:
        super().__init__()
        self.images: list[tuple[str, bytes]] = []

    def handle_starttag(self, tag, attrs):
        if tag != "img" or len(self.images) >= 4:
            return
        src = dict(attrs).get("src") or ""
        prefix, _, data = src.partition(",")
        if not prefix.lower().startswith("data:image/") or not prefix.lower().endswith(";base64"):
            return
        mime = prefix[5:].split(";")[0].lower()
        if mime in _IMAGE_TYPES and data:
            self.images.append((mime, base64.b64decode("".join(data.split()), validate=True)))


def default_socket_path() -> Path:
    env_sock = os.environ.get("RELAY_SOCKET_PATH", "").strip()
    if env_sock:
        return Path(env_sock)
    return default_data_dir() / "relay.sock"


class _ThreadedUnixStreamServer(socketserver.ThreadingMixIn, socketserver.UnixStreamServer):
    daemon_threads = True
    allow_reuse_address = True


class RelayDaemonApp:
    def __init__(
        self,
        *,
        db_path: Optional[Path] = None,
        gateway_url: Optional[str] = None,
        token: Optional[str] = None,
        peer_urls: Optional[list[str]] = None,
        background_poll_sec: float = 4.0,
    ) -> None:
        self.voice = VoiceNotes()
        self.recorder = VoiceRecorder(self.voice)
        self.previews = tempfile.TemporaryDirectory(prefix="relay-previews-")
        self.store = RelayDesktopStore(db_path=db_path)
        self.engine = RelaySyncEngine(
            self.store,
            gateway_url=gateway_url,
            token=token,
            peer_urls=peer_urls,
        )
        self.background_poll_sec = background_poll_sec
        self._stop_event = threading.Event()
        self._active_contact_id = 0
        self._typing_until: dict[tuple[str, str], float] = {}
        # Keep WAL open between short transactions, avoiding a checkpoint on each connection close.
        import sqlite3
        self._wal = sqlite3.connect(self.store.db_path, check_same_thread=False)
        self._wal.execute("PRAGMA journal_mode=WAL")
        self._workers = {}
        with self.store._connect() as db:
            db.execute("UPDATE messages SET delivery_status='unconfirmed' WHERE id IN (SELECT message_row_id FROM sms_outbox WHERE status='sending' AND transport IN ('mobile_peer','kdeconnect'))")
            db.execute("UPDATE sms_outbox SET status='failed' WHERE status='sending' AND transport IN ('mobile_peer','kdeconnect')")
        with self.store._connect() as db:
            db.execute("UPDATE messages SET delivery_status='unconfirmed' WHERE id IN (SELECT mid FROM dispatch WHERE state='inflight')")
            db.execute("UPDATE dispatch SET state='uncertain' WHERE state='inflight'")
        self._last_snapshot = float("-inf")

    def start_background_sync(self) -> None:
        if self.background_poll_sec <= 0:
            return

        def _loop() -> None:
            while not self._stop_event.is_set():
                try:
                    self._recover()
                    self.engine.sync_once(lookback_24h=False, wait=False)
                except Exception:
                    pass
                self._stop_event.wait(self.background_poll_sec)

        def _typing_loop() -> None:
            while not self._stop_event.wait(1.5):
                if time.monotonic() - self._last_snapshot < 10:
                    try:
                        self._poll_typing()
                    except OSError:
                        pass

        threading.Thread(target=_typing_loop, name="relay-typing", daemon=True).start()
        t = threading.Thread(target=_loop, name="relay-bg-sync", daemon=True)
        t.start()

    def _poll_typing(self) -> None:
        token = self.engine.token
        if not token:
            return
        started = time.monotonic()
        status, data, _ = self.engine._http(
            f"{self.engine.gateway_url}/api/relay/typing", token=token, method="GET", timeout_sec=2.0,
        )
        if status == 200 and isinstance(data, dict):
            self._typing_until = {
                (channel, peer): started + min(ms, 6000) / 1000
                for channel, peers in data.items() if channel in ("TG", "SG") and isinstance(peers, dict)
                for peer, ms in peers.items() if type(ms) is int and ms > 0
            }

    def stop(self) -> None:
        self._stop_event.set()
        self._wal.close()
        self.previews.cleanup()
        self.recorder.close()
        self.voice.stop()

    def _attachment(self, chosen: str) -> dict[str, Any]:
        path = Path(chosen)
        if not path.is_file() or not 0 < path.stat().st_size <= 15 * 1024 * 1024:
            return {"ok": False, "error": "Select a nonempty file up to 15 MB"}
        preview = ""
        encoded = _image_preview(path.read_bytes())
        if encoded:
            with tempfile.NamedTemporaryFile(dir=self.previews.name, suffix=".rgba", delete=False) as f:
                f.write(encoded[0])
                preview = f.name
        return {"ok": True, "file_path": chosen, "preview": preview}

    def _paste(self, slots: int) -> dict[str, Any]:
        def read(*args: str) -> bytes:
            with tempfile.TemporaryFile() as output:
                subprocess.run(["wl-paste", "--no-newline", *args], stdout=output,
                               stderr=subprocess.DEVNULL, check=True, timeout=5)
                if output.tell() > 15 * 1024 * 1024:
                    raise OverflowError("Clipboard exceeds 15 MB")
                output.seek(0)
                return output.read()

        offered = {t.split(";")[0].strip().lower(): t for t in read("--list-types").decode().splitlines()}
        uris = next((offered[t] for t in ("text/uri-list", "x-special/gnome-copied-files") if t in offered), None)
        paths = []
        images = []
        # Browsers may also offer the source URL or HTML for a copied image.
        # Prefer the bytes, and never attach the same image twice.
        for mime in _IMAGE_TYPES:
            if mime not in offered:
                continue
            if slots <= 0:
                return {"ok": False, "error": "Attach up to three files"}
            try:
                data = read("--type", offered[mime])
            except subprocess.CalledProcessError:
                continue
            if data:
                images.append((mime, data))
                break
        text = ""
        if not images and "text/html" in offered and "x-special/gnome-copied-files" not in offered:
            parser = _EmbeddedImages()
            try:
                parser.feed(read("--type", offered["text/html"]).decode("utf-8", "replace"))
                parser.close()
                images = parser.images
                if images and "text/plain" in offered:
                    text = read("--type", offered["text/plain"]).decode("utf-8", "replace")
            except (ValueError, subprocess.CalledProcessError):
                if "text/plain" not in offered:
                    raise
        if images:
            if len(images) > min(3, slots):
                return {"ok": False, "error": "Attach up to three files"}
            for mime, data in images:
                with tempfile.NamedTemporaryFile(dir=self.previews.name, prefix="paste-",
                                                 suffix="." + mime.split("/")[1], delete=False) as f:
                    f.write(data)
                    paths.append(f.name)
        elif uris:
            for line in read("--type", uris).decode().splitlines():
                if not line or line.startswith("#") or line in ("copy", "cut"):
                    continue
                uri = urllib.parse.urlsplit(line)
                if uri.scheme != "file" or uri.netloc not in ("", "localhost"):
                    return {"ok": False, "error": "Only local files can be attached"}
                paths.append(urllib.parse.unquote(uri.path))
        elif any(t in offered for t in _IMAGE_TYPES):
            return {"ok": False, "error": "Clipboard image unavailable. Copy the image again."}
        else:
            return {"ok": True, "text": read("--type", "text").decode()}
        if not paths:
            return {"ok": False, "error": "No files on clipboard"}
        if len(paths) > min(3, slots):
            return {"ok": False, "error": "Attach up to three files"}
        files = [self._attachment(path) for path in paths]
        result = {"ok": True, "files": files}
        if text:
            result["text"] = text
        return next((f for f in files if not f["ok"]), result)

    def send_voice(self, cid, channel, path, duration_ms, caption):
        key = "voice-" + self.recorder.key
        separate = channel == "WA" or (channel == "TG" and len(caption.encode("utf-16-le")) > 2048)
        if separate and len(caption.encode("utf-16-le")) > 8192:
            return dict(ok=False,error="Shorten the transcript to 4096 characters")
        result = self._enqueue(dict(op="send_media", contact_id=cid, channel=channel,
            client_message_id=key, file_path=str(path), caption="" if separate else caption,
            voice_seconds=(duration_ms+999)//1000))
        if separate and caption:
            try:
                self._enqueue(dict(op="send",contact_id=cid,channel=channel,client_message_id=key+"-text",text=caption))
            except Exception:
                result.update(keep_text=True,error="Voice saved. Text could not be queued.")
        return result

    def _enqueue(self, req):
        key = str(req["client_message_id"])
        if not re.fullmatch(r"[a-zA-Z0-9._:-]{8,128}", key):
            raise ValueError("Invalid client ID")
        ch = req["channel"]
        cid = int(req["contact_id"])
        media = req["op"] == "send_media"
        if ch not in ("WA", "SG", "TG", "SMS") or (media and ch == "SMS") or cid <= 0:
            raise ValueError("Unsupported recipient")
        with self.store._lock:
            with self.store._connect() as db:
                old = db.execute("SELECT id,contact_id,channel,body FROM messages WHERE client_message_id=?", (key,)).fetchone()
            if old:
                if old[1] != cid or old[2] != ch or (not media and old[3] != req["text"].strip()):
                    raise ValueError("ID already used")
                return dict(ok=True, accepted=True, client_message_id=key, message_row_id=old[0], contact_id=cid)
            req = dict(req)
            if media:
                src = Path(req["file_path"])
                if not src.is_file() or not 0 < src.stat().st_size <= 15*1024*1024:
                    raise ValueError("Missing or oversized file")
                folder = self.store.db_path.parent / "outgoing" / hashlib.sha256(key.encode()).hexdigest()
                folder.mkdir(parents=True, mode=0o700, exist_ok=True)
                dest = folder / src.name
                if src != dest:
                    shutil.copyfile(src, dest)
                req["file_path"] = str(dest)
                mime = mimetypes.guess_type(src.name)[0] or ""
                icon = "📷" if mime.startswith("image/") else "🎥" if mime.startswith("video/") else "📄"
                text = req.get("caption", "").strip() or ("🎤 Voice message" if req.get("voice_seconds") else f"{icon} {src.name}")
                preview = req.pop("preview", "")
                if preview and Path(preview).parent == Path(self.previews.name) and Path(preview).is_file():
                    req["preview"] = str(folder / "thumb.rgba")
                    shutil.copyfile(preview, req["preview"])
                elif not mime.startswith("image/"):
                    req["preview"] = str(dest)
            else:
                text = req["text"]
            identity = self.store.recipient(cid, ch)
            if ch != "SMS" and not identity:
                raise ValueError("No matching recipient")
            req["bound_target"] = identity.get("external_key") or identity.get("conversation_key")
            rec = self.store.record_local_outgoing(contact_id=cid, channel=ch, body=text,
                delivery_status="queued" if ch == "SMS" else "sending",
                client_message_id=key, request=req, reply_to_sender=req.get("reply_to_sender",""),
                reply_to_text=req.get("reply_to_text",""))
        if req.get("voice_seconds"):
            # A cache write cannot revoke an already committed enqueue.
            try:
                (default_data_dir() / "media").mkdir(parents=True,exist_ok=True)
                self.engine._save_voice(rec["message_row_id"],dest.read_bytes())
            except OSError:
                pass
        self._wake(cid)
        return dict(ok=True, accepted=True, client_message_id=key, message_row_id=rec["message_row_id"], contact_id=cid)

    def _wake(self, cid):
        with self.store._lock:
            if cid in self._workers:
                return
            worker = threading.Thread(target=self._dispatch, args=(cid,), daemon=True)
            self._workers[cid] = worker
            worker.start()

    def wait_outbox(self):
        while self._workers:
            for worker in list(self._workers.copy().values()):
                worker.join()

    def _recover(self):
        with self.store._lock, self.store._connect() as db:
            ids = db.execute("""SELECT DISTINCT contact_id FROM dispatch JOIN messages ON mid=id
                                WHERE state IN ('ready','uncertain') AND next_attempt<=?""", (time.time(),)).fetchall()
        for row in ids:
            self._wake(row[0])

    def _dispatch(self, cid):
        try:
            while not self._stop_event.is_set():
                with self.store._lock, self.store._connect(cid) as db:
                    job = db.execute("""SELECT d.* FROM dispatch d JOIN messages m ON m.id=d.mid
                        WHERE m.contact_id=? AND (state='ready' OR (state='uncertain' AND next_attempt<=?))
                        ORDER BY (state='ready') DESC, mid LIMIT 1""", (cid,time.time())).fetchone()
                    if not job or job["next_attempt"] > time.time():
                        self._workers.pop(cid, None)
                        return
                    mid = job["mid"]
                    req = json.loads(job["payload"])
                    key = req["client_message_id"]
                    db.execute("UPDATE dispatch SET state='inflight' WHERE mid=?", (mid,))
                try:
                    if job["state"] == "uncertain":
                        code, data, _ = self.engine._http(
                            self.engine.gateway_url + "/api/relay/receipt?client_message_id=" + urllib.parse.quote(key),
                            method="GET", token=self.engine.token, timeout_sec=6)
                        if code == 200 and isinstance(data, dict) and data.get("ok") and data.get("client_message_id") == key:
                            with self.store._lock, self.store._connect(cid) as db:
                                self.store._confirm(db, mid, req["channel"].lower()+":out:"+str(data["msg_id"]))
                            continue
                        result = {"unconfirmed": True}
                    else:
                        identity = self.store.recipient(cid, req["channel"])
                        if req.get("bound_target") != (identity.get("external_key") or identity.get("conversation_key")):
                            result = dict(ok=False,unconfirmed=False)
                        else:
                            result = self._handle_rpc(req)
                except Exception:
                    result = {"unconfirmed": True}
                if result.get("ok"):
                    continue
                offline = result.get("offline")
                state = "ready" if offline else "failed" if result.get("unconfirmed") is False else "uncertain"
                label = {"ready":"queued","failed":"failed","uncertain":"unconfirmed"}[state]
                with self.store._lock, self.store._connect(cid) as db:
                    if db.execute("UPDATE dispatch SET state=?,next_attempt=? WHERE mid=?",
                                  (state, time.time() + (5 if offline else 30), mid)).rowcount:
                        db.execute("UPDATE messages SET delivery_status=? WHERE id=?", (label, mid))
                # A connection failure has not dispatched this item yet, so it
                # holds the FIFO. An ambiguous request was already dispatched.
                # Only its read-only receipt check should be deferred.
                if offline:
                    return
        finally:
            with self.store._lock:
                if self._workers.get(cid) is threading.current_thread():
                    self._workers.pop(cid, None)

    def handle_rpc(self, req: dict[str, Any]) -> dict[str, Any]:
        if req.get("client_message_id") and req.get("op") in ("send","send_media"):
            try:
                return self._enqueue(req)
            except (ValueError, KeyError, OSError) as exc:
                return {"ok":False,"error":str(exc)}
        response = self._handle_rpc(req)
        if str(req.get("op")).strip() == "send":
            # Snapshot construction and decoration happen after the send commits.
            # A refresh error must never turn a receipt into a retry prompt.
            try:
                cid = int(response.get("contact_id") or req.get("contact_id") or self._active_contact_id)
                snap = self.store.get_snapshot(active_contact_id=cid)
                return self._decorate_snapshot({**response, **snap, "bridges": self.engine.bridges})
            except Exception:
                return response
        return self._decorate_snapshot(response)

    def _decorate_snapshot(self, response: dict[str, Any]) -> dict[str, Any]:
        if "messages" in response:
            self.voice.decorate(response["messages"])
            self._last_snapshot = now = time.monotonic()
            deadlines = self._typing_until
            for contact in response.get("contacts", []):
                contact["typing"] = " · ".join(sorted({
                    identity["channel"] for identity in contact["identities"]
                    if deadlines.get((identity["channel"], identity["external_key"]), 0) > now
                }))
        return response

    def _handle_rpc(self, req: dict[str, Any]) -> dict[str, Any]:
        op = str(req.get("op") or "snapshot").strip()
        try:
            if op == "ping":
                return {"ok": True, "service": "relay-locald", "ts_ms": int(time.time() * 1000)}

            if op == "mentions":
                cid = int(req["contact_id"])
                snap = self.store.get_snapshot(active_contact_id=cid)
                contact = next((c for c in snap["contacts"] if c["id"] == cid and c["is_group"]), None)
                channel = req.get("channel", "TG")
                if not contact or channel not in ("TG", "SG", "WA"):
                    return {"members": []}
                identity = next((i for i in contact["identities"] if i["channel"] == channel), None)
                if not identity or not self.engine.token:
                    return {"members": []}
                jid = identity.get("external_key") or identity.get("conversation_key")
                if not jid or not (jid.endswith("@g.us") if channel == "WA" else
                                   jid.startswith("group:" if channel == "SG" else "tg:")):
                    return {"members": []}
                query = urllib.parse.urlencode({"chat_jid": jid})
                status, data, _ = self.engine._http(
                    f"{self.engine.gateway_url}/api/relay/mentions?{query}",
                    token=self.engine.token, method="GET", timeout_sec=7.0,
                )
                return data if status == 200 and isinstance(data, dict) else {"members": []}

            if op == "retry":
                cid = int(req["contact_id"])
                with self.store._lock, self.store._connect(cid) as db:
                    row = db.execute("SELECT id FROM messages WHERE client_message_id=? AND contact_id=?",
                                     (req["client_message_id"],cid)).fetchone()
                    if row and db.execute("UPDATE dispatch SET state='ready', next_attempt=0 WHERE mid=? AND state='failed'", (row[0],)).rowcount:
                        db.execute("UPDATE messages SET delivery_status='sending' WHERE id=?", (row[0],))
                self._wake(cid)
                return self._handle_rpc(dict(op="snapshot",active_contact_id=cid))

            if op == "voice_draft":
                return self.recorder.handle(req, self if req.get("durable") else self.engine)

            if op in ("play_voice", "seek_voice", "transcribe"):
                cid, mid = int(req["contact_id"]), int(req["message_id"])
                snap = self.store.get_snapshot(active_contact_id=cid)
                path = default_data_dir() / "media" / f"voice_{mid}.audio"
                if any(m["id"] == mid and m["contact_id"] == cid and m["media_path"] == str(path)
                       for m in snap["messages"]):
                    seek = max(0, int(req["position_ms"])) if op == "seek_voice" else None
                    self.voice.toggle(path, op == "transcribe", seek)
                return {"ok": True, **snap, "bridges": self.engine.bridges}

            if op in ("snapshot", "sync"):
                extra = {}
                if op == "sync":
                    extra["sync"] = self.engine.sync_once(lookback_24h=bool(req.get("lookback_24h", False)))
                cid = int(req.get("active_contact_id") or self._active_contact_id or 0)
                visible = req.get("visible_ids")
                if cid > 0 and op == "snapshot" and isinstance(visible, list) and visible:
                    self.store.mark_visible(cid, visible)
                target = self.engine.take_notification() if req.get("consume_notification") else None
                if target:
                    cid, extra["notification_message_id"] = target
                    self.store.mark_read_locally(cid)
                if cid > 0:
                    self._active_contact_id = cid
                active = sorted(k for k, v in self._typing_until.items() if v > time.monotonic())
                with self.store._lock:
                    other = max([self.store.global_revision] + [
                        v for k,v in self.store.thread_revisions.items() if k != cid])
                    prefix = str(hash((cid,other,str(self.engine.bridges),str(active)))) + ":"
                    revision = prefix + str(self.store.generation)
                scoped = bool(cid and not target and op == "snapshot"
                              and str(req.get("revision","")).startswith(prefix))
                extra["scoped"] = scoped
                if not target and op == "snapshot" and req.get("revision") == revision:
                    self._last_snapshot = time.monotonic()
                    return dict(ok=True, unchanged=True)
                extra["revision"] = revision
                snap = self.store.get_snapshot(
                    active_contact_id=cid,
                    scoped=scoped, thread_limit=300 if target else int(req.get("thread_limit") or 120),
                )
                return {
                    "ok": True, **extra, **snap,
                    "bridges": self.engine.bridges,
                    "last_sync_ms": self.engine.last_sync_ms,
                    "last_error": self.engine.last_error,
                }

            if op == "select_contact":
                cid = int(req.get("contact_id") or 0)
                self._active_contact_id = cid
                if cid > 0 and bool(req.get("mark_read_locally", True)):
                    self.store.mark_read_locally(cid)
                snap = self.store.get_snapshot(active_contact_id=cid)
                return {"ok": True, **snap, "bridges": self.engine.bridges}

            if op == "mark_read_locally":
                for cid in (req.get("contact_ids") or [req.get("contact_id")]):
                    if cid and int(cid) > 0:
                        self.store.mark_read_locally(int(cid))
                snap = self.store.get_snapshot(active_contact_id=self._active_contact_id)
                return {"ok": True, **snap, "bridges": self.engine.bridges}

            if op == "send_read_receipt":
                cid = int(req.get("contact_id") or self._active_contact_id or 0)
                if cid > 0:
                    self.store.mark_read_receipt_sent(cid)
                snap = self.store.get_snapshot(active_contact_id=cid)
                return {"ok": True, **snap, "bridges": self.engine.bridges}

            if op == "set_pinned":
                pinned = bool(req.get("pinned", True))
                valid_cids: list[int] = []
                for cid in (req.get("contact_ids") or [req.get("contact_id")]):
                    if cid and int(cid) > 0:
                        self.store.set_pinned(int(cid), pinned)
                        valid_cids.append(int(cid))
                if valid_cids:
                    threading.Thread(
                        target=self.engine.push_favorites,
                        args=(valid_cids, pinned),
                        daemon=True,
                    ).start()
                snap = self.store.get_snapshot(active_contact_id=self._active_contact_id)
                return {"ok": True, **snap, "bridges": self.engine.bridges}

            if op == "set_hidden":
                self.store.set_hidden(int(req["contact_id"]), bool(req["hidden"]))
                return {"ok": True, **self.store.get_snapshot(active_contact_id=self._active_contact_id),
                        "bridges": self.engine.bridges}

            if op == "set_archived":
                archived = bool(req.get("archived", True))
                for cid in (req.get("contact_ids") or [req.get("contact_id")]):
                    if cid and int(cid) > 0:
                        self.store.set_archived(int(cid), archived)
                snap = self.store.get_snapshot(active_contact_id=self._active_contact_id)
                return {"ok": True, **snap, "bridges": self.engine.bridges}

            if op == "merge_contacts":
                primary = int(req.get("primary_id") or 0)
                secondary = int(req.get("secondary_id") or 0)
                merged = self.store.merge_contacts(primary, secondary)
                if merged:
                    self._active_contact_id = primary
                snap = self.store.get_snapshot(active_contact_id=self._active_contact_id)
                return {"ok": merged, **snap, "bridges": self.engine.bridges}

            if op == "send":
                return self.engine.send_message(
                    contact_id=int(req.get("contact_id") or 0),
                    channel=str(req.get("channel") or "WA"),
                    to_target=str(req.get("to_target") or ""),
                    chat_name=str(req.get("chat_name") or ""),
                    text=str(req.get("text") or ""),
                    reply_to_sender=str(req.get("reply_to_sender") or ""),
                    reply_to_text=str(req.get("reply_to_text") or ""),
                    reply_to_message_id=int(req.get("reply_to_message_id") or 0),
                    client_message_id=req.get("client_message_id",""),
                    mentions=req.get("mentions") or req.get("signal_mentions"),
                )

            if op == "send_media":
                res = self.engine.send_media(
                    contact_id=int(req.get("contact_id") or self._active_contact_id or 0),
                    channel=str(req.get("channel") or "SG"),
                    file_path=str(req.get("file_path") or ""),
                    caption=str(req.get("caption") or ""),
                    client_message_id=req.get("client_message_id",""),
                    voice_seconds=int(req.get("voice_seconds",0)),
                )
                if req.get("client_message_id"):
                    return res
                snap = self.store.get_snapshot(active_contact_id=self._active_contact_id)
                return {**res, **snap, "bridges": self.engine.bridges}

            if op == "save_media_portal":
                src_path = str(req.get("src_path") or "")
                def_name = str(req.get("default_name") or "relay_file")
                if src_path:
                    threading.Thread(
                        target=portal_save_file,
                        args=(src_path, def_name),
                        daemon=True,
                    ).start()
                return {"ok": True}

            if op == "pick_media":
                chosen = portal_open_file("Attach photo or file")
                if not chosen:
                    return {"ok": True, "file_path": ""}
                return self._attachment(chosen)

            if op == "paste":
                try:
                    return self._paste(int(req.get("slots", 3)))
                except OverflowError:
                    return {"ok": False, "error": "Clipboard exceeds 15 MB"}
                except subprocess.TimeoutExpired:
                    return {"ok": False, "error": "Clipboard timed out. Copy again and retry."}
                except (OSError, ValueError, subprocess.SubprocessError):
                    return {"ok": False, "error": "Cannot paste this clipboard selection"}

            if op == "edit":
                return self.engine.edit_message(int(req.get("message_id") or 0),
                                                str(req.get("original") or ""), str(req.get("text") or ""))

            if op == "react":
                res = self.engine.send_reaction(
                    message_id=int(req.get("message_id") or 0),
                    emoji=str(req.get("emoji") or ""),
                    remove=bool(req.get("remove", False)),
                )
                snap = self.store.get_snapshot(active_contact_id=self._active_contact_id)
                return {**res, **snap, "bridges": self.engine.bridges}

            if op == "search":
                hits = self.store.search_messages(
                    str(req.get("query") or ""),
                    limit=int(req.get("limit") or 30),
                )
                return {"ok": True, "hits": hits}

            return {"ok": False, "error": f"Unknown op: {op}"}
        except Exception as exc:
            return {"ok": False, "error": str(exc)[:240]}


def serve_unix_socket(app: RelayDaemonApp, socket_path: Path) -> None:
    socket_path.parent.mkdir(parents=True, exist_ok=True)
    if socket_path.exists():
        # Check if another live relay-locald already owns the socket
        probe = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        try:
            probe.settimeout(0.5)
            probe.connect(str(socket_path))
            probe.sendall(b'{"op":"ping"}\n')
            line = probe.makefile("r", encoding="utf-8").readline()
            if '"relay-locald"' in line:
                return
        except Exception:
            socket_path.unlink(missing_ok=True)
        finally:
            probe.close()

    class _Handler(socketserver.StreamRequestHandler):
        def handle(self) -> None:
            for raw in self.rfile:
                line = raw.decode("utf-8", errors="replace").strip()
                if not line:
                    continue
                try:
                    req = json.loads(line)
                    resp = app.handle_rpc(req if isinstance(req, dict) else {})
                except Exception as exc:
                    resp = {"ok": False, "error": f"bad_json: {exc}"}
                payload = json.dumps(resp, ensure_ascii=False) + "\n"
                self.wfile.write(payload.encode("utf-8"))
                self.wfile.flush()

    server = _ThreadedUnixStreamServer(str(socket_path), _Handler)
    os.chmod(socket_path, 0o600)
    app.start_background_sync()

    def _shutdown(*_: Any) -> None:
        app.stop()
        threading.Thread(target=server.shutdown, daemon=True).start()

    signal.signal(signal.SIGTERM, _shutdown)
    signal.signal(signal.SIGINT, _shutdown)
    try:
        server.serve_forever()
    finally:
        app.stop()
        server.server_close()
        socket_path.unlink(missing_ok=True)


def run_self_test() -> int:
    with tempfile.TemporaryDirectory(prefix="relay_locald_test_") as td:
        tmp = Path(td)
        sent_peer_sms: list[dict[str, Any]] = []
        mobile_online = False

        def fake_http(
            url: str,
            *,
            token: str,
            method: str = "GET",
            payload: Optional[dict[str, Any]] = None,
            timeout_sec: float = 8.0,
        ) -> tuple[int, Any, str]:
            if url.endswith("/api/relay/bridges/status"):
                return 200, {
                    "ok": True,
                    "bridges": [
                        {"channel": "SG", "label": "Signal", "status": "connected", "connected": True, "detail": "Connected"},
                        {"channel": "WA", "label": "WhatsApp", "status": "connected", "connected": True, "detail": "Connected"},
                        {"channel": "TG", "label": "Telegram", "status": "connected", "connected": True, "detail": "Connected"},
                    ],
                }, ""
            if "/api/relay/messages?" in url:
                return 200, [
                    {
                        "msg_id": "tg:424242:100",
                        "channel": "TG",
                        "chat_jid": "tg:424242",
                        "chat_name": "Claire Martin",
                        "sender": "Claire Martin",
                        "text": "Tu as vu le doc sur Scribe ?",
                        "ts_unix": int(time.time()) - 120,
                        "from_me": False,
                    }
                ], ""
            if url.endswith("/relay/peer/status"):
                if not mobile_online:
                    return 0, None, "offline"
                return 200, {"ok": True, "device": "Motorola Razr 60 Ultra", "sms_ready": True}, ""
            if "/relay/peer/messages?" in url:
                return 200, {
                    "ok": True,
                    "messages": [
                        {
                            "msg_id": "sms:in:201",
                            "channel": "SMS",
                            "chat_jid": "33612345678",
                            "chat_phone": "33612345678",
                            "chat_name": "Claire Martin",
                            "sender": "Claire Martin",
                            "text": "SMS recu sur le Razr",
                            "ts_unix": int(time.time()) - 90,
                            "from_me": False,
                        },
                        {
                            "msg_id": "sms:out:202",
                            "channel": "SMS",
                            "chat_jid": "33612345678",
                            "chat_phone": "33612345678",
                            "chat_name": "Claire Martin",
                            "sender": "Thomas",
                            "text": "SMS envoye depuis le Razr",
                            "ts_unix": int(time.time()) - 60,
                            "from_me": True,
                        },
                    ],
                }, ""
            if url.endswith("/relay/peer/sms/send"):
                sent_peer_sms.append(payload or {})
                return 200, {"ok": True, "channel": "SMS", "delivery_status": "sent"}, ""
            if url.endswith("/api/relay/send"):
                ch = (payload or {}).get("channel")
                if ch == "SMS":
                    return 400, {"detail": "offline"}, "offline"
                return 200, {"ok": True, "channel": ch, "chat_jid": "tg:424242", "msg_id": "999", "ts": int(time.time())}, ""
            return 404, None, "not_found"

        os.environ["RELAY_DISABLE_KDECONNECT"] = "1"
        app = RelayDaemonApp(
            db_path=tmp / "relay.db",
            gateway_url="https://gateway.local",
            token="test-tok",
            peer_urls=["http://10.88.50.11:8766"],
            background_poll_sec=0.0,
        )
        app.engine._http = fake_http

        # 1. Sync while Razr is offline -> TG arrives, SMS is queued when sent
        r1 = app.handle_rpc({"op": "sync"})
        assert r1["ok"] and len(r1["contacts"]) == 1
        cid = r1["contacts"][0]["id"]
        # Stealth read check: unread_local == 1, has_unacked_remote == True
        assert r1["contacts"][0]["unread_local"] == 1
        # Exercise the real favorite query without showing a toast during the self-test.
        from unittest.mock import patch
        from .sync import _PILImage, _monogram

        assert _monogram("LFG Labs <> ZkNox") == ("LZ", "#08746E")
        assert _monogram("📷 Relay")[0] == "RE"
        assert _monogram("Éva Martin")[0] == "ÉM"
        assert _monogram("✨")[0] == "?"

        app.store.set_pinned(cid, True)
        with (
            patch.dict("os.environ", {"RELAY_DATA_DIR": str(tmp)}),
            patch("shutil.which", return_value="notify-send"),
            patch("threading.Thread") as notify,
        ):
            avatar = tmp / "contact.rgba"
            app.store.set_contact_avatar(cid, str(avatar))
            def toast_args() -> list[str]:
                notify.reset_mock()
                app.engine._notify_new_favorites(0)
                notify.assert_called_once()
                args, contact, message = notify.call_args.kwargs["args"]
                assert contact == cid and message > 0 and "--action=default=Open" in args
                return args

            assert ("-i" in toast_args()) == (_PILImage is not None)
            avatar.write_bytes(b"bad")
            assert ("-i" in toast_args()) == (_PILImage is not None)
            if _PILImage is not None:
                avatar.write_bytes(bytes([1, 0, 1, 0, 128, 0, 0, 128]))
                args = toast_args()
                assert args[-2:] == ["Claire Martin (TG)", "Tu as vu le doc sur Scribe ?"]
                with _PILImage.open(args[args.index("-i") + 1]) as icon:
                    assert icon.getpixel((0, 0)) == (255, 0, 0, 128)

                import io

                photo = io.BytesIO()
                _PILImage.new("RGB", (240, 160), "blue").save(photo, "PNG")
                row = dict(app.store.list_new_favorite_incoming(0)[0],
                           remote_msg_id="tg:42:91", body="🖼️ Caption")
                with (
                    patch.object(app.store, "list_new_favorite_incoming", return_value=[row]),
                    patch.object(app.engine, "_http_bytes", return_value=photo.getvalue()) as fetch,
                ):
                    app.engine._notify_new_favorites(0, "test")
                    assert fetch.call_args.args[0].endswith("/items/tg_42_91/bytes")
                    args = notify.call_args.kwargs["args"][0]
                    assert args[-1] == "Caption"
                    path = args[args.index("-i") + 1]
                    assert f"string:image-path:{path}" in args
                    with _PILImage.open(path) as icon:
                        assert icon.getpixel((50, 50)) == (0, 0, 255)
                        assert icon.getpixel((150, 150)) == (255, 0, 0)
                    for body in ("① Photo", "🖼 View once", "Just text"):
                        row["body"] = body
                        app.engine._notify_new_favorites(0, "test")
                        assert notify.call_args.kwargs["args"][0][-1] == body.removeprefix("🖼 ")
                    fetch.assert_called_once()
                    row["avatar_path"] = ""
                    app.engine._notify_new_favorites(0, "test")
                    assert "/api/relay/avatar?" in fetch.call_args.args[0]
                    args = notify.call_args.kwargs["args"][0]
                    with _PILImage.open(args[args.index("-i") + 1]) as icon:
                        assert icon.getpixel((0, 0)) == (0, 0, 255, 255)
        app.store.set_pinned(cid, False)

        with patch(__name__ + ".portal_open_file") as picker, patch.object(app.engine, "send_media") as upload:
            picker.return_value = None
            assert app.handle_rpc({"op": "pick_media"})["file_path"] == ""
            document = tmp / "draft.pdf"
            document.write_bytes(b"test document")
            picker.return_value = str(document)
            assert app.handle_rpc({"op": "pick_media"}) == {
                "ok": True, "file_path": str(document), "preview": "",
            }
            if _PILImage is not None:
                picker.return_value = str(avatar.with_suffix(".png"))
                picked = app.handle_rpc({"op": "pick_media"})
                assert Path(picked["preview"]).read_bytes() == _image_preview(Path(picker.return_value).read_bytes())[0]
            upload.assert_not_called()
            upload.return_value = {"ok": False, "error": "offline"}
            failed = app.handle_rpc({
                "op": "send_media", "contact_id": cid, "channel": "TG",
                "file_path": str(document), "caption": "Draft",
            })
            assert not failed["ok"] and failed["error"] == "offline"
            upload.assert_called_once_with(contact_id=cid, channel="TG", file_path=str(document), caption="Draft", client_message_id="", voice_seconds=0)

        r_sel = app.handle_rpc({"op": "select_contact", "contact_id": cid})
        c_after = r_sel["contacts"][0]
        assert c_after["unread_local"] == 0 and c_after["has_unacked_remote"] is True

        # Queue SMS while mobile is offline
        r_sms = app.handle_rpc(
            {"op": "send", "contact_id": cid, "channel": "SMS", "to_target": "+33612345678", "text": "Queued from Mac"}
        )
        assert r_sms["ok"] and r_sms["queued"] is True and r_sms["pending_sms_count"] == 1

        assert r_sms['contacts'][0]['last_incoming_channel'] == 'TG'
        assert r_sms['contacts'][0]['last_channel'] == 'SMS'

        # 2. Razr connects! Sync pulls mobile incoming + mobile-sent SMS (auto-merged into Claire Martin!)
        #    AND automatically transmits the queued Mac -> Razr SMS!
        mobile_online = True
        r2 = app.handle_rpc({"op": "sync"})
        assert r2["ok"] and r2["pending_sms_count"] == 0
        assert len(sent_peer_sms) == 1 and sent_peer_sms[0]["text"] == "Queued from Mac"
        assert len(r2["contacts"]) == 1  # TG + SMS merged under Claire Martin!
        assert set(r2["contacts"][0]["channels"]) == {"TG", "SMS"}
        assert len(r2["messages"]) == 4  # TG in + SMS in + SMS sent-from-Razr + SMS sent-from-Mac!
        sms_bridge = next(b for b in r2["bridges"] if b["channel"] == "SMS")
        assert sms_bridge["connected"] is True

        tg_id = next(m["id"] for m in r2["messages"] if m["channel"] == "TG")
        def reactions():
            return next(m["reactions"] for m in app.store.get_snapshot(active_contact_id=cid)["messages"]
                        if m["id"] == tg_id)
        with patch.object(app.engine, "_http", return_value=(200, {"ok": True}, "")) as http:
            for emoji in ("❤️", "🔥"):
                assert app.engine.send_reaction(message_id=tg_id, emoji=emoji)["ok"]
                assert http.call_args.kwargs["payload"]["target_msg_id"] == "tg:424242:100"
                assert [r["emoji"] for r in reactions()] == [emoji]
            http.return_value = (502, {}, "offline")
            assert not app.engine.send_reaction(message_id=tg_id, emoji="🔥", remove=True)["ok"]
            assert len(reactions()) == 1
            http.return_value = (200, {"ok": True}, "")
            assert app.engine.send_reaction(message_id=tg_id, emoji="🔥", remove=True)["ok"]
            assert not reactions()

        # A bridge may return success without an ID on consecutive sends.
        app.engine._http = lambda *a, **kw: (200, {'ok': True}, '')
        for body in ('first', 'second'):
            sent = app.handle_rpc({'op': 'send', 'contact_id': cid, 'channel': 'TG', 'text': body})
            assert sent['ok'] and any(m['id'] == sent['message_row_id'] and m['body'] == body for m in sent['messages'])
        app.engine._http = lambda *a, **kw: (503, {}, 'offline')
        failed = app.handle_rpc({'op': 'send', 'contact_id': cid, 'channel': 'TG', 'text': 'unsent'})
        assert not failed['ok'] and all(m['body'] != 'unsent' for m in failed['messages'])

    print("relay-locald self-test ok (multi-channel merge + stealth read + mobile SMS sync & reconnect outbox)")
    return 0


def main(argv: Optional[list[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Relay Desktop local sync & Mobile SMS bridge daemon")
    parser.add_argument("--socket", default="", help="AF_UNIX socket path")
    parser.add_argument("--db", default="", help="SQLite database path")
    parser.add_argument("--poll-sec", type=float, default=4.0, help="Background sync interval in seconds")
    parser.add_argument("--self-test", action="store_true", help="Run deterministic offline/online SMS & sync self-test")
    parser.add_argument("--sync-once", action="store_true", help="Run a single live sync pass and print summary JSON")
    args = parser.parse_args(argv)

    if args.self_test:
        return run_self_test()

    db_path = Path(args.db) if args.db else None
    sock_path = Path(args.socket) if args.socket else default_socket_path()
    app = RelayDaemonApp(db_path=db_path, background_poll_sec=float(args.poll_sec))

    if args.sync_once:
        res = app.handle_rpc({"op": "sync", "lookback_24h": False})
        summary = {
            "ok": res.get("ok"),
            "contacts": len(res.get("contacts") or []),
            "active_messages": len(res.get("messages") or []),
            "pending_sms_count": res.get("pending_sms_count", 0),
            "bridges": [
                {"channel": b.get("channel"), "status": b.get("status"), "connected": b.get("connected")}
                for b in (res.get("bridges") or [])
            ],
            "last_error": res.get("last_error", ""),
        }
        print(json.dumps(summary, indent=2))
        return 0 if res.get("ok") else 1

    serve_unix_socket(app, sock_path)
    return 0


if __name__ == "__main__":
    sys.exit(main())
