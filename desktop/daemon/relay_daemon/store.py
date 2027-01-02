"""Local SQLite multi-identity inbox store for Relay Desktop.

Mirrors the exact domain semantics of Android's `RelayStore.kt`:
- 4 unified channels: WhatsApp (`WA`), Signal (`SG`), Telegram (`TG`), Mobile SMS (`SMS`)
- Multi-identity contact auto-merging by normalized display name and trailing 8 phone digits,
  plus manual 2-contact merge (`LIER`)
- Stealth reading: `is_read_locally` is separate from `is_read_receipt_sent` (`VU`)
- Transactional / OTP / short-code SMS auto-classification (`is_alert`)
- Durable `sms_outbox` queue (`queued` -> `sent` | `failed`) so SMS composed on Desktop while
  the mobile is offline are persisted and automatically transmitted when the mobile connects.
"""

from __future__ import annotations

from collections.abc import Iterator
from contextlib import closing, contextmanager
import hashlib
import json
import os
import re
import sqlite3
import threading
import time
import unicodedata
from pathlib import Path
from typing import Any, Optional

OUTGOING_SENDER = "Thomas"
MIN_MATCH_DIGITS = 8

_SYSTEM_NOISE_TITLES = {
    "whatsapp",
    "telegram",
    "signal",
    "messages",
    "recent whatsapp messages",
    "whatsapp web",
}

# A numeric sender can be a regular phone. Require both a service keyword
# and a short number before grouping its incoming SMS with authentication alerts.
_AUTH_HINT = re.compile(
    r"\b(?:otp|code|passcode|verification|verify|pin|2fa|c[oó]digo|verificaç[aã]o|authentification)\b",
    re.IGNORECASE,
)
_AUTH_NUMBER = re.compile(r"\b(?:\d{4,8}|\d{3}[- ]\d{3})\b")

_OTP_BODY_RE = re.compile(
    r"(?:\b(?:otp|code|verification|verify|passcode|pin|2fa|security code|"
    r"code de v[eé]rification|code de s[eé]curit[eé]|ne le partagez)\b|\b\d{4,8}\b)",
    re.IGNORECASE,
)

_SCHEMA_SQL = """
CREATE TABLE IF NOT EXISTS contacts (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  display_name TEXT NOT NULL,
  is_pinned INTEGER NOT NULL DEFAULT 0,
  is_archived INTEGER NOT NULL DEFAULT 0,
  avatar_path TEXT NOT NULL DEFAULT '',
  created_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS identities (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  contact_id INTEGER NOT NULL REFERENCES contacts(id) ON DELETE CASCADE,
  channel TEXT NOT NULL,
  conversation_key TEXT NOT NULL,
  raw_title TEXT NOT NULL DEFAULT '',
  phone_or_handle TEXT NOT NULL DEFAULT '',
  external_key TEXT NOT NULL DEFAULT '',
  UNIQUE(channel, conversation_key)
);
CREATE INDEX IF NOT EXISTS idx_identities_contact ON identities(contact_id);

CREATE TABLE IF NOT EXISTS messages (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  remote_msg_id TEXT UNIQUE,
  contact_id INTEGER NOT NULL REFERENCES contacts(id) ON DELETE CASCADE,
  channel TEXT NOT NULL,
  conversation_key TEXT NOT NULL,
  sender TEXT NOT NULL,
  body TEXT NOT NULL,
  timestamp_ms INTEGER NOT NULL,
  is_outgoing INTEGER NOT NULL DEFAULT 0,
  is_read_locally INTEGER NOT NULL DEFAULT 0,
  is_read_receipt_sent INTEGER NOT NULL DEFAULT 0,
  delivery_status TEXT NOT NULL DEFAULT 'sent',
  reply_to_sender TEXT NOT NULL DEFAULT '',
  reply_to_text TEXT NOT NULL DEFAULT '',
  edited_at_ms INTEGER NOT NULL DEFAULT 0,
  media_path TEXT NOT NULL DEFAULT '',
  media_w INTEGER NOT NULL DEFAULT 0,
  media_h INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_messages_contact_ts ON messages(contact_id, timestamp_ms);
CREATE INDEX IF NOT EXISTS idx_messages_ts ON messages(timestamp_ms);

-- Only transitions to read are published, never historical backfill defaults.
CREATE TABLE IF NOT EXISTS relay_pending_reads (
  message_id INTEGER PRIMARY KEY REFERENCES messages(id) ON DELETE CASCADE
);
CREATE TRIGGER IF NOT EXISTS queue_relay_read AFTER UPDATE OF is_read_locally ON messages
WHEN OLD.is_read_locally=0 AND NEW.is_read_locally=1 AND NEW.is_outgoing=0
BEGIN INSERT OR IGNORE INTO relay_pending_reads VALUES(NEW.id); END;

CREATE TABLE IF NOT EXISTS reactions (
  message_id INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
  sender TEXT NOT NULL,
  emoji TEXT NOT NULL,
  is_outgoing INTEGER NOT NULL DEFAULT 0,
  timestamp_ms INTEGER NOT NULL,
  PRIMARY KEY(message_id, sender, emoji)
);

CREATE TABLE IF NOT EXISTS sms_outbox (
  client_msg_id TEXT PRIMARY KEY,
  message_row_id INTEGER NOT NULL DEFAULT 0,
  contact_id INTEGER NOT NULL DEFAULT 0,
  to_phone TEXT NOT NULL,
  chat_name TEXT NOT NULL DEFAULT '',
  body TEXT NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('queued','sending','sent','failed')),
  transport TEXT NOT NULL DEFAULT '',
  remote_outbox_id TEXT NOT NULL DEFAULT '',
  error TEXT NOT NULL DEFAULT '',
  created_ms INTEGER NOT NULL,
  updated_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS sync_meta (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL
);
"""


def can_edit_message(row: sqlite3.Row | dict[str, Any]) -> bool:
    if (not row["is_outgoing"] or row["delivery_status"] != "sent" or row["media_path"]
            or not row["body"].strip() or row["body"].startswith(("🎤 ", "📷 ", "🎥 ", "📄 ", "[Image]", "[Video]"))):
        return False
    # Mobile peer exports can have synthetic hashes. They are not provider IDs.
    pattern = {"TG": r"tg:(?:out|[0-9]+):[1-9][0-9]*", "SG": r"sg:.+:[0-9]{13}",
               "WA": r"(?:wa:out:)?[A-Za-z0-9_-]+"}.get(row["channel"])
    return bool(pattern and re.fullmatch(pattern, row["remote_msg_id"] or ""))


def default_data_dir() -> Path:
    env_dir = os.environ.get("RELAY_DATA_DIR", "").strip()
    if env_dir:
        return Path(env_dir)
    xdg = os.environ.get("XDG_DATA_HOME", "").strip()
    base = Path(xdg) if xdg else (Path.home() / ".local" / "share")
    return base / "relay"


def sanitize_display_name(raw: str) -> str:
    if not raw:
        return ""
    chars: list[str] = []
    for ch in raw:
        if ch in ("\u00a0", "\u202f"):
            chars.append(" ")
        elif unicodedata.category(ch) == "Cf":
            continue
        else:
            chars.append(ch)
    cleaned = " ".join("".join(chars).strip().split())
    if cleaned.startswith("~ "):
        cleaned = cleaned[2:].strip()
    elif len(cleaned) > 1 and cleaned[0] == "~" and cleaned[1].isalpha():
        cleaned = cleaned[1:].strip()
    return "" if cleaned.casefold() == "null" else cleaned


def _is_uuid(key: str) -> bool:
    return bool(re.fullmatch(
        r"[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}", key, re.I
    ))


def looks_like_opaque_hash(raw: str) -> bool:
    t = (raw or "").strip()
    if len(t) < 32 or "@" in t or " " in t:
        return False
    has_letter = any(c.isalpha() for c in t)
    has_sym = any(c in "+/=" for c in t)
    mostly_token = all(c.isalnum() or c in "+/=_-:" for c in t)
    return mostly_token and has_letter and (has_sym or 40 <= len(t) <= 52)


def normalize_phone_digits(raw: str) -> str:
    if not raw or looks_like_opaque_hash(raw):
        return ""
    t = raw.strip()
    if t.lower().startswith(("tg:", "group:", "ndid_", "did_")) or t.lower().endswith("@lid"):
        return ""
    if len(t) == 36 and t.count("-") == 4:
        return ""
    before_at = t.split("@", 1)[0]
    user_part = before_at.split(":", 1)[0] if "@" in t else before_at
    return "".join(c for c in user_part if c.isdigit())


def extract_telegram_chat_id(raw: str) -> str:
    t = (raw or "").strip()
    if not t:
        return ""
    for pfx in ("tg:", "ndid_", "did_"):
        if t.lower().startswith(pfx):
            t = t[len(pfx):]
            break
    if t.startswith("-100"):
        t = t[4:]
    elif t.startswith("-"):
        t = t[1:]
    return t if (len(t) >= 5 and t.isdigit()) else ""


def phone_digits_match(a: str, b: str) -> bool:
    if len(a) < MIN_MATCH_DIGITS or len(b) < MIN_MATCH_DIGITS:
        return False
    return a[-MIN_MATCH_DIGITS:] == b[-MIN_MATCH_DIGITS:]


def normalize_channel(raw: str) -> str:
    c = (raw or "").strip().upper()
    if c in ("WA", "WHATSAPP"):
        return "WA"
    if c in ("SG", "SIGNAL"):
        return "SG"
    if c in ("TG", "TELEGRAM"):
        return "TG"
    if c in ("SMS", "MMS", "TEXT"):
        return "SMS"
    return "WA"


def is_transactional_sms_sender(
    display_name: str,
    identities: list[dict[str, Any]],
    last_body: str = "",
) -> bool:
    if not identities or any(i.get("channel") != "SMS" for i in identities):
        return False
    name = sanitize_display_name(display_name)
    if not name:
        return False
    digits_only = "".join(c for c in name if c.isdigit())
    has_letters = any(c.isalpha() for c in name)
    if not has_letters and 3 <= len(digits_only) <= 6:
        return True
    has_phone = any(
        len(normalize_phone_digits(str(i.get("phone_or_handle") or ""))) >= MIN_MATCH_DIGITS
        or len(normalize_phone_digits(str(i.get("conversation_key") or ""))) >= MIN_MATCH_DIGITS
        or len(normalize_phone_digits(str(i.get("external_key") or ""))) >= MIN_MATCH_DIGITS
        for i in identities
    )
    if not has_phone:
        looks_sender_id = (
            all(c.isalnum() or c in "-_." for c in name)
            and (" " not in name)
            and (name == name.upper() or bool(_OTP_BODY_RE.search(last_body or "")))
        )
        if looks_sender_id:
            return True
        if all(
            any(c.isalpha() for c in str(i.get("conversation_key") or ""))
            and len(normalize_phone_digits(str(i.get("conversation_key") or ""))) < MIN_MATCH_DIGITS
            for i in identities
        ):
            return True
    return False


def video_preview_suffix(header: bytes) -> str:
    """Older Telegram video archive entries contain only a still image."""
    if header.startswith(b"\xff\xd8\xff"):
        return ".preview.jpg"
    if header.startswith(b"RIFF") and header[8:12] == b"WEBP":
        return ".preview.webp"
    if header.startswith(b"\x89PNG\r\n\x1a\n"):
        return ".preview.png"
    return ""


class RelayDesktopStore:
    """Thread-safe SQLite store for Relay Desktop."""

    def __init__(self, db_path: Optional[Path] = None) -> None:
        self.db_path = Path(db_path) if db_path is not None else (default_data_dir() / "relay_desktop.db")
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._lock = threading.RLock()
        with self._connect() as conn:
            conn.executescript(_SCHEMA_SQL)
            c_cols = {str(r["name"]) for r in conn.execute("PRAGMA table_info(contacts)").fetchall()}
            if "visibility_stamp" not in c_cols:
                conn.execute("ALTER TABLE contacts ADD COLUMN visibility_stamp INTEGER NOT NULL DEFAULT 0")
            if "avatar_path" not in c_cols:
                conn.execute("ALTER TABLE contacts ADD COLUMN avatar_path TEXT NOT NULL DEFAULT ''")
            m_cols = {str(r["name"]) for r in conn.execute("PRAGMA table_info(messages)").fetchall()}
            if "client_message_id" not in m_cols:
                conn.execute("ALTER TABLE messages ADD COLUMN client_message_id TEXT")
            conn.execute("CREATE UNIQUE INDEX IF NOT EXISTS message_client ON messages(client_message_id)")
            conn.execute("""CREATE TABLE IF NOT EXISTS dispatch(
                mid INTEGER PRIMARY KEY REFERENCES messages(id) ON DELETE CASCADE,
                payload TEXT NOT NULL, state TEXT NOT NULL, next_attempt INTEGER DEFAULT 0)""")
            if "media_path" not in m_cols:
                conn.execute("ALTER TABLE messages ADD COLUMN media_path TEXT NOT NULL DEFAULT ''")
            if "media_w" not in m_cols:
                conn.execute("ALTER TABLE messages ADD COLUMN media_w INTEGER NOT NULL DEFAULT 0")
            if "media_h" not in m_cols:
                conn.execute("ALTER TABLE messages ADD COLUMN media_h INTEGER NOT NULL DEFAULT 0")
            self.generation = time.time_ns()
            self.global_revision = self.generation
            self.thread_revisions = {}
            self._repair_signal_names(conn)
            self._repair_video_previews(conn)
            conn.commit()

    @staticmethod
    def _repair_video_previews(conn: sqlite3.Connection) -> None:
        # Keep the original path valid for open viewers and for rollback.
        media = default_data_dir() / "media"
        for mid, name in conn.execute("SELECT id, media_path FROM messages WHERE media_path LIKE '%.mp4'"):
            path = media / f"msg_{mid}.mp4"
            if str(path) != name or path.is_symlink():
                continue
            try:
                with path.open("rb") as stream:
                    suffix = video_preview_suffix(stream.read(12))
                if not suffix:
                    continue
                preview = path.with_suffix(suffix)
                if not preview.exists():
                    preview.hardlink_to(path)
                if preview.is_symlink() or not preview.samefile(path):
                    continue
            except OSError:
                continue
            conn.execute("UPDATE messages SET media_path=? WHERE id=?", (str(preview), mid))

    @staticmethod
    def _repair_signal_names(conn: sqlite3.Connection) -> None:
        # Only infer a name from a single direct peer, never from group authors
        # or a contact shared by multiple identities.
        rows = conn.execute("""
            SELECT i.*, c.display_name FROM identities i JOIN contacts c ON c.id=i.contact_id
            WHERE i.channel='SG' AND (lower(trim(c.display_name))='null'
                OR lower(trim(i.raw_title))='null' OR c.display_name=i.conversation_key)
              AND NOT EXISTS (SELECT 1 FROM identities j WHERE j.contact_id=c.id AND j.id<>i.id)
        """).fetchall()
        for row in rows:
            key = row["conversation_key"]
            if not _is_uuid(key):
                continue
            names = {sanitize_display_name(m["sender"]) for m in conn.execute("""
                SELECT DISTINCT sender FROM messages WHERE contact_id=? AND channel='SG'
                AND conversation_key=? AND is_outgoing=0
            """, (row["contact_id"], key))}
            names.discard("")
            if len(names) == 1:
                name = names.pop()
                if name.lower() not in _SYSTEM_NOISE_TITLES and name != key:
                    RelayDesktopStore._enrich_identity(conn, row["id"], row["contact_id"], name, "", key)

    @contextmanager
    def _connect(self, changed_thread=None) -> Iterator[sqlite3.Connection]:
        conn = sqlite3.connect(str(self.db_path), timeout=8.0)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL")
        conn.execute("PRAGMA foreign_keys=ON")
        conn.execute("PRAGMA busy_timeout=5000")
        conn.execute("PRAGMA synchronous=NORMAL")
        with closing(conn), conn:
            try:
                yield conn
            finally:
                if conn.total_changes:
                    self.generation += 1
                    if changed_thread:
                        self.thread_revisions[changed_thread] = self.generation
                    else:
                        self.global_revision = self.generation

    def get_meta(self, key: str, default: str = "") -> str:
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT value FROM sync_meta WHERE key = ?", (key,)).fetchone()
            return str(row["value"]) if row is not None else default

    def set_meta(self, key: str, value: str) -> None:
        with self._lock, self._connect() as conn:
            conn.execute(
                "INSERT INTO sync_meta(key, value) VALUES(?, ?) "
                "ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                (key, str(value)),
            )
            conn.commit()

    def _resolve_or_create_contact(
        self,
        conn: sqlite3.Connection,
        *,
        channel: str,
        conversation_key: str,
        raw_title: str,
        phone_or_handle: str = "",
        external_key: str = "",
        incoming_peer: bool = False,
    ) -> tuple[int, str]:
        ch = normalize_channel(channel)
        conv_key = (conversation_key or external_key or phone_or_handle or raw_title).strip()
        clean_title = sanitize_display_name(raw_title)
        same_as_self = clean_title.casefold() == OUTGOING_SENDER.casefold()
        if clean_title.lower() in _SYSTEM_NOISE_TITLES or (same_as_self and not incoming_peer):
            clean_title = ""
        digits = normalize_phone_digits(phone_or_handle) or normalize_phone_digits(conv_key)
        tg_id = extract_telegram_chat_id(external_key or conv_key) if ch == "TG" else ""
        ext_key = (external_key or conv_key).strip()
        display_fallback = clean_title or (f"+{digits}" if digits and not conv_key.startswith("+") else conv_key)

        # 1. Exact identity match on same channel
        rows = conn.execute(
            "SELECT i.*, c.display_name FROM identities i JOIN contacts c ON c.id = i.contact_id"
        ).fetchall()
        for r in rows:
            if r["channel"] == ch:
                r_conv = str(r["conversation_key"] or "")
                r_ext = str(r["external_key"] or "")
                if r_conv.lower() == conv_key.lower() or (ext_key and r_ext.lower() == ext_key.lower()):
                    self._enrich_identity(conn, int(r["id"]), int(r["contact_id"]), clean_title, digits, ext_key)
                    return int(r["contact_id"]), r_conv
                if tg_id and (extract_telegram_chat_id(r_conv) == tg_id or extract_telegram_chat_id(r_ext) == tg_id):
                    self._enrich_identity(conn, int(r["id"]), int(r["contact_id"]), clean_title, digits, ext_key)
                    return int(r["contact_id"]), r_conv

        # 2. Same-channel or cross-channel match by trailing 8 phone digits
        matched_contact_id: Optional[int] = None
        if len(digits) >= MIN_MATCH_DIGITS:
            for r in rows:
                cand_digits = (
                    normalize_phone_digits(str(r["phone_or_handle"] or ""))
                    or normalize_phone_digits(str(r["external_key"] or ""))
                    or normalize_phone_digits(str(r["conversation_key"] or ""))
                )
                if phone_digits_match(digits, cand_digits):
                    matched_contact_id = int(r["contact_id"])
                    if r["channel"] == ch:
                        self._enrich_identity(conn, int(r["id"]), matched_contact_id, clean_title, digits, ext_key)
                        return matched_contact_id, str(r["conversation_key"])

        # 3. Cross-channel auto-merge by exact normalized human display name
        if matched_contact_id is None and clean_title and not same_as_self and any(c.isalpha() for c in clean_title):
            norm_lower = clean_title.lower()
            c_row = conn.execute(
                "SELECT id FROM contacts WHERE LOWER(TRIM(display_name)) = ? LIMIT 1",
                (norm_lower,),
            ).fetchone()
            if c_row is not None:
                matched_contact_id = int(c_row["id"])

        now_ms = int(time.time() * 1000)
        if matched_contact_id is None:
            cur = conn.execute(
                "INSERT INTO contacts(display_name, created_ms) VALUES(?, ?)",
                (display_fallback, now_ms),
            )
            matched_contact_id = int(cur.lastrowid)
        elif clean_title and any(c.isalpha() for c in clean_title):
            # Upgrade bare phone number display_name when we learn a human name
            cur_disp = conn.execute(
                "SELECT display_name FROM contacts WHERE id = ?",
                (matched_contact_id,),
            ).fetchone()
            if cur_disp and not any(c.isalpha() for c in str(cur_disp["display_name"] or "")):
                conn.execute(
                    "UPDATE contacts SET display_name = ? WHERE id = ?",
                    (clean_title, matched_contact_id),
                )

        conn.execute(
            """
            INSERT OR IGNORE INTO identities(
              contact_id, channel, conversation_key, raw_title, phone_or_handle, external_key
            ) VALUES (?, ?, ?, ?, ?, ?)
            """,
            (
                matched_contact_id,
                ch,
                conv_key,
                clean_title or display_fallback,
                digits or phone_or_handle.strip(),
                ext_key,
            ),
        )
        return matched_contact_id, conv_key

    @staticmethod
    def _enrich_identity(
        conn: sqlite3.Connection,
        identity_id: int,
        contact_id: int,
        clean_title: str,
        digits: str,
        ext_key: str,
    ) -> None:
        if digits:
            conn.execute(
                "UPDATE identities SET phone_or_handle = ? WHERE id = ? AND phone_or_handle = ''",
                (digits, identity_id),
            )
        if ext_key:
            conn.execute(
                "UPDATE identities SET external_key = ? WHERE id = ? AND external_key = ''",
                (ext_key, identity_id),
            )
        if clean_title and clean_title != ext_key and any(c.isalpha() for c in clean_title):
            conn.execute(
                "UPDATE identities SET raw_title = ? WHERE id = ? AND (raw_title = '' "
                "OR lower(trim(raw_title)) = 'null' OR (raw_title = conversation_key AND ?) "
                "OR raw_title GLOB '[+0-9 -]*')",
                (clean_title, identity_id, _is_uuid(ext_key)),
            )
            c_row = conn.execute("SELECT display_name FROM contacts WHERE id = ?", (contact_id,)).fetchone()
            if c_row and (
                (_is_uuid(ext_key) and c_row["display_name"] == ext_key)
                or not any(c.isalpha() for c in sanitize_display_name(c_row["display_name"]))
            ):
                conn.execute("UPDATE contacts SET display_name = ? WHERE id = ?", (clean_title, contact_id))

    def ingest_remote_message(self, item: dict[str, Any]) -> bool:
        """Idempotently ingest a message, edit, or reaction from Spark Gateway or Mobile Peer."""
        ch = normalize_channel(str(item.get("channel") or "WA"))
        chat_jid = str(item.get("chat_jid") or "").strip()
        chat_phone = str(item.get("chat_phone") or "").strip()
        chat_name = sanitize_display_name(str(item.get("chat_name") or ""))
        sender = sanitize_display_name(str(item.get("sender") or ""))
        text = str(item.get("text") or "").strip()
        if text.lower() in ("null", "none"):
            text = ""
        raw_ts = int(item.get("ts_ms") or item.get("ts_unix") or 0)
        if raw_ts <= 0 or not chat_jid:
            return False
        ts_ms = raw_ts if raw_ts >= 100_000_000_000 else raw_ts * 1000
        from_me = bool(item.get("from_me", False))
        remote_id = str(item.get("msg_id") or "").strip()

        is_call = ch == "WA" and remote_id.startswith("wa:call:")
        react_emoji = str(item.get("reaction_emoji") or "").strip()
        react_target_raw = int(item.get("reaction_target_ts") or 0)
        react_remove = bool(item.get("reaction_remove", False))
        edited_target_raw = int(item.get("edited_target_ts") or 0)

        with self._lock, self._connect() as conn:
            # A replay can carry a newer Telegram title even when we already
            # have the message. Only replace an automatic, single-chat label.
            if (ch == "TG" and chat_jid.startswith("tg:") and chat_name
                    and chat_name != chat_jid and chat_name != OUTGOING_SENDER
                    and not from_me and not react_emoji and not edited_target_raw):
                row = conn.execute("""
                    SELECT i.id, i.contact_id FROM identities i
                    JOIN contacts c ON c.id=i.contact_id
                    WHERE i.channel='TG' AND i.external_key=? AND i.raw_title<>?
                      AND c.display_name=i.raw_title
                      AND NOT EXISTS (SELECT 1 FROM identities j
                                      WHERE j.contact_id=c.id AND j.id<>i.id)
                      AND NOT EXISTS (SELECT 1 FROM messages m
                                      WHERE m.contact_id=c.id AND m.is_outgoing=0 AND m.timestamp_ms>?)
                """, (chat_jid, chat_name, ts_ms)).fetchone()
                if row:
                    conn.execute("UPDATE contacts SET display_name=? WHERE id=?", (chat_name, row["contact_id"]))
                    conn.execute("UPDATE identities SET raw_title=? WHERE id=?", (chat_name, row["id"]))

            # Resolve keyed receipts before title matching. Repeated sync pages
            # should not re-create identities or dirty an unchanged conversation.
            client = str(item.get("client_message_id") or "") if from_me else ""
            if client and remote_id and not (edited_target_raw or react_emoji or react_remove):
                own = conn.execute("""SELECT id,remote_msg_id,delivery_status FROM messages
                                      WHERE client_message_id=? AND channel=? AND is_outgoing=1""",
                                   (client,ch)).fetchone()
                if own:
                    if own["delivery_status"] != "sent" or not own["remote_msg_id"]:
                        self._confirm(conn, own["id"], remote_id)
                    return False
            incoming_peer = not from_me and ch == "SG" and _is_uuid(chat_jid)
            if incoming_peer and sender and (chat_name == chat_jid or chat_name.casefold() == OUTGOING_SENDER.casefold()):
                chat_name = sender
            # A Signal group author cannot identify the group.
            sender_hint = sender if not from_me and (ch != "SG" or not chat_jid.startswith("group:")) else ""
            title_hint = chat_name or sender_hint or chat_phone or chat_jid
            contact_id, conv_key = self._resolve_or_create_contact(
                conn,
                channel=ch,
                conversation_key=chat_jid,
                raw_title=title_hint,
                incoming_peer=incoming_peer,
                phone_or_handle=chat_phone,
                external_key=chat_jid,
            )

            if item.get("is_pinned") is True:
                conn.execute("UPDATE contacts SET is_pinned = 1 WHERE id = ?", (contact_id,))

            # 1. Reaction event
            if react_emoji and react_target_raw > 0:
                target_ms = react_target_raw if react_target_raw >= 100_000_000_000 else react_target_raw * 1000
                if ch == "TG":
                    target_id = str(item.get("reaction_target_id") or "")
                    if not target_id.startswith(chat_jid + ":"):
                        return False
                    mid = target_id.split(":")[-1]
                    t_row = conn.execute(
                        """SELECT id FROM messages WHERE channel='TG' AND contact_id=? AND conversation_key=?
                           AND remote_msg_id IN (?, ?, ?) ORDER BY (remote_msg_id=?) DESC LIMIT 1""",
                        (contact_id, conv_key, target_id, f"tg:out:{mid}", mid, target_id),
                    ).fetchone()
                    if t_row is None:
                        rows = conn.execute(
                            """SELECT id FROM messages WHERE channel='TG' AND contact_id=? AND conversation_key=?
                               AND is_outgoing=? AND timestamp_ms BETWEEN ? AND ? AND substr(trim(body),1,120)=?""",
                            (contact_id, conv_key, int(bool(item.get("reaction_target_from_me"))),
                             target_ms - 15000, target_ms + 15000, item.get("reaction_target_body")),
                        ).fetchall()
                        t_row = rows[0] if len(rows) == 1 else None
                else:
                    t_row = conn.execute(
                        """
                        SELECT id FROM messages
                        WHERE contact_id = ? AND channel = ?
                          AND timestamp_ms BETWEEN ? AND ?
                        ORDER BY ABS(timestamp_ms - ?) ASC LIMIT 1
                        """,
                        (contact_id, ch, target_ms - 15_000, target_ms + 15_000, target_ms),
                    ).fetchone()
                if t_row is None:
                    return False
                actor = OUTGOING_SENDER if from_me else (sender or title_hint)
                if ch == "TG" and from_me:
                    conn.execute("DELETE FROM reactions WHERE message_id=? AND is_outgoing=1", (t_row["id"],))
                if react_remove:
                    conn.execute(
                        "DELETE FROM reactions WHERE message_id = ? AND sender = ? AND emoji = ?",
                        (int(t_row["id"]), actor, react_emoji),
                    )
                else:
                    conn.execute(
                        """
                        INSERT OR REPLACE INTO reactions(message_id, sender, emoji, is_outgoing, timestamp_ms)
                        VALUES (?, ?, ?, ?, ?)
                        """,
                        (int(t_row["id"]), actor, react_emoji, 1 if from_me else 0, ts_ms),
                    )
                conn.commit()
                return True

            if not text:
                return False

            # 1b. Text-formatted reaction fallback (e.g. "Reacted ❤️ to \"...\"" / "A réagi par ❤️ à « … »")
            if not react_emoji:
                m_react = re.match(
                    r"^(?:Reacted|A réagi(?: par)?)\s+(\S{1,8})\s+(?:to|à)\s+[\"\u201c\u00ab](.+)[\"\u201d\u00bb]\s*$",
                    text,
                    re.IGNORECASE,
                )
                if m_react:
                    em = m_react.group(1).strip()
                    snippet = m_react.group(2).strip().lower()[:60]
                    cand_rows = conn.execute(
                        """
                        SELECT id, body FROM messages
                        WHERE contact_id = ? AND channel = ?
                        ORDER BY timestamp_ms DESC LIMIT 40
                        """,
                        (contact_id, ch),
                    ).fetchall()
                    target_mid = None
                    for cr in cand_rows:
                        b = str(cr["body"] or "").strip().lower()
                        if snippet and (snippet in b or b in snippet):
                            target_mid = int(cr["id"])
                            break
                    if target_mid is not None:
                        actor = OUTGOING_SENDER if from_me else (sender or title_hint)
                        conn.execute(
                            """
                            INSERT OR REPLACE INTO reactions(message_id, sender, emoji, is_outgoing, timestamp_ms)
                            VALUES (?, ?, ?, ?, ?)
                            """,
                            (target_mid, actor, em, 1 if from_me else 0, ts_ms),
                        )
                        conn.commit()
                        return True

            # Confirmed Relay edits carry the original gateway ID. Never retarget
            # them by proximity when another message arrived in the same second.
            target = str(item.get("edited_target_id") or "")
            if edited_target_raw > 0 and target:
                alias = target
                if ch == "TG" and from_me:
                    mid = target.split(":")[-1]
                    alias = f"{chat_jid}:{mid}" if target.startswith("tg:out:") else f"tg:out:{mid}"
                cur = conn.execute(
                    "UPDATE messages SET body=?, edited_at_ms=? WHERE remote_msg_id IN (?,?) AND channel=? "
                    "AND contact_id=? AND is_outgoing=? AND edited_at_ms<=? AND body<>?",
                    (text, ts_ms, target, alias, ch, contact_id, int(from_me), ts_ms, text),
                )
                conn.commit()
                return cur.rowcount > 0

            # 2. Edit event
            if edited_target_raw > 0:
                target_ms = edited_target_raw if edited_target_raw >= 100_000_000_000 else edited_target_raw * 1000
                if ch == "SG":
                    # Linked-device edits can say from_me=false. The original SG
                    # ID encodes the chat and millisecond send time. Only the
                    # target second survives sync, so never guess between rows.
                    event = re.fullmatch(r"(sg:-?[0-9]+:)[0-9]+:edit:[0-9]+", remote_id)
                    if not event:
                        return False
                    pattern = f"{event[1]}{target_ms // 1000}[0-9][0-9][0-9]"
                    matches = conn.execute(
                        "SELECT id FROM messages WHERE channel='SG' AND contact_id=? "
                        "AND remote_msg_id GLOB ? LIMIT 2", (contact_id, pattern),
                    ).fetchall()
                    if len(matches) != 1:
                        return False
                    t_row = matches[0]
                else:
                    t_row = conn.execute(
                        """
                        SELECT id FROM messages
                        WHERE contact_id = ? AND channel = ? AND is_outgoing = ?
                          AND timestamp_ms BETWEEN ? AND ?
                        ORDER BY ABS(timestamp_ms - ?) ASC LIMIT 1
                        """,
                        (contact_id, ch, int(from_me), target_ms - 15_000, target_ms + 15_000, target_ms),
                    ).fetchone()
                # An unmatched edit is never a new message.
                if t_row is None:
                    return False
                cur = conn.execute(
                    "UPDATE messages SET body=?, edited_at_ms=? WHERE id=? AND edited_at_ms<=? AND body<>?",
                    (text, ts_ms, int(t_row["id"]), ts_ms, text),
                )
                conn.commit()
                return cur.rowcount > 0

            # 3. Exact remote_msg_id or 5-second body+direction deduplication
            if remote_id:
                dup = conn.execute(
                    "SELECT id, delivery_status FROM messages WHERE remote_msg_id = ? LIMIT 1",
                    (remote_id,),
                ).fetchone()
                if dup is not None:
                    if is_call and (" Missed " in text or " · " in text):
                        changed = conn.execute(
                            """UPDATE messages SET body=? WHERE id=? AND is_outgoing=?
                               AND body IN ('📞 Incoming voice call', '📹 Incoming video call',
                                            '📞 Outgoing voice call', '📹 Outgoing video call')""",
                            (text, dup["id"], int(from_me)),
                        ).rowcount
                        conn.commit()
                        return bool(changed)
                    if dup["delivery_status"] in ("queued", "sending"):
                        conn.execute("UPDATE messages SET delivery_status = 'sent' WHERE id = ?", (int(dup["id"]),))
                        conn.commit()
                    return False

            near = conn.execute(
                """
                SELECT id, delivery_status FROM messages
                WHERE contact_id = ? AND channel = ? AND is_outgoing = ?
                  AND client_message_id IS NULL AND body = ? AND ABS(timestamp_ms - ?) <= 8000
                LIMIT 1
                """,
                (contact_id, ch, 1 if from_me else 0, text, ts_ms),
            ).fetchall()
            # Identical incoming WhatsApp messages and rapid redials have distinct IDs.
            # Keep fuzzy matching for echoes of locally sent messages.
            if near and not is_call and not client and not (ch == "WA" and remote_id and (not from_me or text.startswith("①"))):
                row0 = near[0]
                if row0["delivery_status"] in ("queued", "sending"):
                    conn.execute(
                        "UPDATE messages SET delivery_status = 'sent', remote_msg_id = COALESCE(remote_msg_id, ?) WHERE id = ?",
                        (remote_id or None, int(row0["id"])),
                    )
                    conn.commit()
                return False

            # Historical messages older than 18 hours default to locally read on initial backfill
            # so a fresh desktop install only highlights genuinely recent unread threads.
            age_ms = max(0, int(time.time() * 1000) - ts_ms)
            read_local = 1 if (from_me or age_ms > 18 * 3600 * 1000) else 0
            read_remote = 1 if (from_me or age_ms > 18 * 3600 * 1000) else 0
            delivery = "sent_mobile" if (from_me and ch == "SMS" and "out:smsq_" not in remote_id) else "sent"

            conn.execute(
                """
                INSERT INTO messages(
                  remote_msg_id, contact_id, channel, conversation_key, sender, body,
                  timestamp_ms, is_outgoing, is_read_locally, is_read_receipt_sent,
                  delivery_status, reply_to_sender, reply_to_text
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    remote_id or None,
                    contact_id,
                    ch,
                    conv_key,
                    OUTGOING_SENDER if from_me else (sender or title_hint),
                    text,
                    ts_ms,
                    1 if from_me else 0,
                    read_local,
                    read_remote,
                    delivery,
                    sanitize_display_name(str(item.get("reply_to_sender") or "")),
                    str(item.get("reply_to_text") or "").strip()[:240],
                ),
            )
            if from_me and not is_call:
                # An outgoing message on this channel implies incoming messages before it were acknowledged
                conn.execute(
                    """
                    UPDATE messages
                    SET is_read_locally = 1, is_read_receipt_sent = 1
                    WHERE contact_id = ? AND channel = ? AND timestamp_ms <= ?
                    """,
                    (contact_id, ch, ts_ms),
                )
            if client:
                conn.execute("UPDATE messages SET client_message_id=? WHERE remote_msg_id=?", (client, remote_id))
            conn.commit()
            return True

    @staticmethod
    def _confirm(conn, mid, remote):
        if remote:
            conn.execute("UPDATE messages SET delivery_status='sent',remote_msg_id=? WHERE id=?", (remote, mid))
        else:
            conn.execute("UPDATE messages SET delivery_status='sent' WHERE id=?", (mid,))
        conn.execute("UPDATE sms_outbox SET status='sent' WHERE message_row_id=? AND status!='sent'", (mid,))
        conn.execute("DELETE FROM dispatch WHERE mid=?", (mid,))

    def recipient(self, cid, channel):
        with self._lock, self._connect() as db:
            row = db.execute("""SELECT i.*,c.display_name FROM identities i JOIN contacts c
                              ON c.id=i.contact_id WHERE i.contact_id=? AND i.channel=? ORDER BY i.id LIMIT 1""",
                             (cid, channel)).fetchone()
            return dict(row) if row else {}

    def record_local_outgoing(
        self,
        *,
        contact_id: Optional[int] = None,
        channel: str,
        to_target: str = "",
        chat_name: str = "",
        body: str,
        delivery_status: str = "sent",
        remote_msg_id: str = "",
        client_message_id: str = "",
        request: Optional[dict] = None,
        reply_to_sender: str = "",
        reply_to_text: str = "",
    ) -> dict[str, Any]:
        ch = normalize_channel(channel)
        clean_body = body.strip()
        if not clean_body:
            raise ValueError("Message body cannot be empty")
        now_ms = int(time.time() * 1000)
        with self._lock, self._connect(contact_id) as conn:
            if client_message_id:
                old = conn.execute("SELECT id,contact_id,channel,body FROM messages WHERE client_message_id=?",
                                   (client_message_id,)).fetchone()
                if old:
                    if old["contact_id"] != contact_id or old["channel"] != ch or old["body"] != clean_body:
                        raise ValueError("Client message ID conflict")
                    if request is None:
                        self._confirm(conn, old["id"], remote_msg_id)
                    return {"message_row_id": old["id"], "contact_id": old["contact_id"]}
            if contact_id is not None and contact_id > 0:
                c_row = conn.execute("SELECT id, display_name FROM contacts WHERE id = ?", (contact_id,)).fetchone()
                if c_row is None:
                    raise KeyError(f"Unknown contact_id {contact_id}")
                cid = int(c_row["id"])
                disp_name = str(c_row["display_name"])
                id_row = conn.execute(
                    "SELECT * FROM identities WHERE contact_id = ? AND channel = ? LIMIT 1",
                    (cid, ch),
                ).fetchone()
                if id_row is not None:
                    conv_key = str(id_row["conversation_key"])
                    phone_or_handle = str(id_row["phone_or_handle"] or "")
                    ext_key = str(id_row["external_key"] or "")
                else:
                    # Fallback phone digits from another identity on this merged contact
                    any_phone_row = conn.execute(
                        "SELECT phone_or_handle FROM identities WHERE contact_id = ? AND phone_or_handle != '' LIMIT 1",
                        (cid,),
                    ).fetchone()
                    phone_or_handle = (
                        to_target.strip()
                        or (str(any_phone_row["phone_or_handle"]) if any_phone_row else "")
                    )
                    conv_key = phone_or_handle or disp_name
                    ext_key = conv_key
                    conn.execute(
                        """
                        INSERT OR IGNORE INTO identities(
                          contact_id, channel, conversation_key, raw_title, phone_or_handle, external_key
                        ) VALUES (?, ?, ?, ?, ?, ?)
                        """,
                        (cid, ch, conv_key, disp_name, phone_or_handle, ext_key),
                    )
            else:
                target = to_target.strip()
                if not target:
                    raise ValueError("Recipient target is required when contact_id is omitted")
                cid, conv_key = self._resolve_or_create_contact(
                    conn,
                    channel=ch,
                    conversation_key=target,
                    raw_title=chat_name or target,
                    phone_or_handle=target,
                    external_key=target,
                )
                c_row = conn.execute("SELECT display_name FROM contacts WHERE id = ?", (cid,)).fetchone()
                disp_name = str(c_row["display_name"]) if c_row else (chat_name or target)
                phone_or_handle = target
                ext_key = target

            cur = conn.execute(
                """
                INSERT INTO messages(
                  remote_msg_id, contact_id, channel, conversation_key, sender, body,
                  timestamp_ms, is_outgoing, is_read_locally, is_read_receipt_sent,
                  delivery_status, reply_to_sender, reply_to_text
                ) VALUES (?, ?, ?, ?, ?, ?, ?, 1, 1, 1, ?, ?, ?)
                """,
                (
                    remote_msg_id or None,
                    cid,
                    ch,
                    conv_key,
                    OUTGOING_SENDER,
                    clean_body,
                    now_ms,
                    delivery_status,
                    sanitize_display_name(reply_to_sender),
                    reply_to_text.strip()[:240],
                ),
            )
            msg_row_id = int(cur.lastrowid)
            if client_message_id:
                conn.execute("UPDATE messages SET client_message_id=? WHERE id=?", (client_message_id, msg_row_id))
            if request and ch == "SMS":
                phone = phone_or_handle or conv_key
                digits = normalize_phone_digits(phone)
                dest = "+" + digits if len(digits) >= 10 else phone
                conn.execute("""INSERT INTO sms_outbox(client_msg_id,message_row_id,contact_id,to_phone,chat_name,
                              body,status,remote_outbox_id,created_ms,updated_ms) VALUES(?,?,?,?,?,?,'queued','',?,?)""",
                             (client_message_id,msg_row_id,cid,dest,disp_name,clean_body,now_ms,now_ms))
            elif request:
                conn.execute("INSERT INTO dispatch(mid,payload,state) VALUES(?,?,'ready')",
                             (msg_row_id,json.dumps(request)))
                if request.get("preview"):
                    conn.execute("UPDATE messages SET media_path=? WHERE id=?", (request["preview"],msg_row_id))
            conn.execute(
                "UPDATE messages SET is_read_locally = 1, is_read_receipt_sent = 1 WHERE contact_id = ? AND channel = ?",
                (cid, ch),
            )
            conn.commit()
            return {
                "message_row_id": msg_row_id,
                "contact_id": cid,
                "channel": ch,
                "conversation_key": conv_key,
                "phone_or_handle": phone_or_handle,
                "external_key": ext_key,
                "display_name": disp_name,
                "timestamp_ms": now_ms,
            }

    def enqueue_local_sms_outbox(
        self,
        *,
        client_msg_id: str,
        message_row_id: int,
        contact_id: int,
        to_phone: str,
        chat_name: str,
        body: str,
        remote_outbox_id: str = "",
    ) -> None:
        now_ms = int(time.time() * 1000)
        with self._lock, self._connect() as conn:
            conn.execute(
                """
                INSERT OR REPLACE INTO sms_outbox(
                  client_msg_id, message_row_id, contact_id, to_phone, chat_name, body,
                  status, remote_outbox_id, created_ms, updated_ms
                ) VALUES (?, ?, ?, ?, ?, ?, 'queued', ?, ?, ?)
                """,
                (
                    client_msg_id,
                    message_row_id,
                    contact_id,
                    to_phone.strip(),
                    chat_name.strip(),
                    body.strip(),
                    remote_outbox_id.strip(),
                    now_ms,
                    now_ms,
                ),
            )
            conn.execute(
                "UPDATE messages SET delivery_status = 'queued' WHERE id = ?",
                (message_row_id,),
            )
            conn.commit()

    def list_pending_sms_outbox(self) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM sms_outbox WHERE status IN ('queued','sending') ORDER BY created_ms ASC"
            ).fetchall()
            return [dict(r) for r in rows]

    def update_sms_outbox_status(
        self,
        client_msg_id: str,
        *,
        status: str,
        transport: str = "",
        remote_outbox_id: str = "",
        error: str = "",
    ) -> None:
        now_ms = int(time.time() * 1000)
        with self._lock, self._connect() as conn:
            row = conn.execute(
                "SELECT message_row_id,status FROM sms_outbox WHERE client_msg_id = ?",
                (client_msg_id,),
            ).fetchone()
            if row is not None and row["status"] == "sent":
                return
            conn.execute(
                """
                UPDATE sms_outbox
                SET status = ?,
                    transport = CASE WHEN ? != '' THEN ? ELSE transport END,
                    remote_outbox_id = CASE WHEN ? != '' THEN ? ELSE remote_outbox_id END,
                    error = ?,
                    updated_ms = ?
                WHERE client_msg_id = ?
                """,
                ("failed" if status == "unconfirmed" else status, transport, transport, remote_outbox_id, remote_outbox_id, error[:240], now_ms, client_msg_id),
            )
            if row is not None and int(row["message_row_id"]) > 0:
                msg_delivery = status if status in ("sent","failed","unconfirmed") else "queued"
                conn.execute(
                    "UPDATE messages SET delivery_status = ? WHERE id = ?",
                    (msg_delivery, int(row["message_row_id"])),
                )
            conn.commit()

    def read_sync_rows(self) -> list[tuple[str, bool]]:
        with self._lock, self._connect() as conn:
            return [(row[0], bool(row[1])) for row in conn.execute("""
                SELECT m.remote_msg_id, p.message_id IS NOT NULL FROM messages m
                LEFT JOIN relay_pending_reads p ON m.id=p.message_id
                WHERE m.is_outgoing=0 AND length(m.remote_msg_id) BETWEEN 1 AND 512
                AND (m.is_read_locally=0 OR p.message_id IS NOT NULL)
                ORDER BY p.message_id IS NOT NULL DESC, m.id DESC""")]

    def apply_read_sync(self, sent: list[str], matched: list[str]) -> None:
        if not sent and not matched:
            return
        with self._lock, self._connect() as conn:
            conn.executemany("""UPDATE messages SET is_read_locally=1
                WHERE remote_msg_id=? AND is_outgoing=0 AND is_read_locally=0""",
                ((mid,) for mid in matched))
            # Retire only successful uploads and reads already known to the server.
            conn.executemany("""DELETE FROM relay_pending_reads WHERE message_id=(
                SELECT id FROM messages WHERE remote_msg_id=?)""",
                ((mid,) for mid in sent + matched))

    def mark_visible(self, contact_id: int, ids: list[int]) -> None:
        with self._lock, self._connect() as conn:
            conn.executemany("""UPDATE messages SET is_read_locally=1 WHERE id=? AND contact_id=?
                AND is_outgoing=0 AND is_read_locally=0""",
                ((mid, contact_id) for mid in ids if type(mid) is int and 0 < mid < 2**63))

    def mark_read_locally(self, contact_id: int) -> None:
        """Stealth read: marks messages read locally WITHOUT sending remote read receipts."""
        with self._lock, self._connect() as conn:
            conn.execute(
                "UPDATE messages SET is_read_locally = 1 WHERE contact_id = ? AND is_read_locally = 0",
                (contact_id,),
            )
            conn.commit()

    def mark_read_receipt_sent(self, contact_id: int) -> None:
        """Explicit `VU` acknowledgement: marks both local and remote read state."""
        with self._lock, self._connect() as conn:
            conn.execute(
                "UPDATE messages SET is_read_locally = 1, is_read_receipt_sent = 1 WHERE contact_id = ?",
                (contact_id,),
            )
            conn.commit()

    def set_pinned(self, contact_id: int, pinned: bool) -> None:
        with self._lock, self._connect() as conn:
            conn.execute(
                "UPDATE contacts SET is_pinned = ? WHERE id = ?",
                (1 if pinned else 0, contact_id),
            )
            conn.commit()

    def set_hidden(self, cid: int, hidden: bool) -> None:
        # Positive timestamps hide, negative timestamps restore. Keep both for offline peers.
        with self._lock, self._connect() as conn:
            conn.execute("UPDATE contacts SET visibility_stamp=? * MAX(ABS(visibility_stamp)+1, ?) WHERE id=?",
                         (1 if hidden else -1, int(time.time() * 1000), cid))
            conn.commit()

    def visibility(self, incoming: Optional[dict] = None) -> dict[str, int]:
        with self._lock, self._connect() as conn:
            changes = {}
            rows = conn.execute("""SELECT c.id, c.visibility_stamp, i.channel, i.external_key, i.conversation_key
                                   FROM contacts c JOIN identities i ON i.contact_id=c.id""")
            for cid, stamp, channel, ext, conv in rows:
                for key in (ext, conv):
                    if not key or not key.strip():
                        continue
                    identity = f"{channel}:{key.strip()}".lower()
                    if stamp:
                        changes[identity] = stamp
                    remote = (incoming or {}).get(identity)
                    if type(remote) is int and abs(stamp) < abs(remote) < 2**63 - 1:
                        conn.execute("UPDATE contacts SET visibility_stamp=? WHERE id=? AND ABS(visibility_stamp) < ?",
                                     (remote, cid, abs(remote)))
            conn.commit()
            return changes

    def set_archived(self, contact_id: int, archived: bool) -> None:
        with self._lock, self._connect() as conn:
            conn.execute(
                "UPDATE contacts SET is_archived = ? WHERE id = ?",
                (1 if archived else 0, contact_id),
            )
            conn.commit()

    def merge_contacts(self, primary_id: int, secondary_id: int) -> bool:
        """Manual `LIER` merge: folds all identities & messages of `secondary_id` into `primary_id`."""
        if primary_id == secondary_id or primary_id <= 0 or secondary_id <= 0:
            return False
        with self._lock, self._connect() as conn:
            p = conn.execute("SELECT id FROM contacts WHERE id = ?", (primary_id,)).fetchone()
            s = conn.execute("SELECT id FROM contacts WHERE id = ?", (secondary_id,)).fetchone()
            if p is None or s is None:
                return False
            conn.execute(
                "UPDATE OR IGNORE identities SET contact_id = ? WHERE contact_id = ?",
                (primary_id, secondary_id),
            )
            conn.execute("DELETE FROM identities WHERE contact_id = ?", (secondary_id,))
            conn.execute(
                "UPDATE messages SET contact_id = ? WHERE contact_id = ?",
                (primary_id, secondary_id),
            )
            conn.execute(
                "UPDATE sms_outbox SET contact_id = ? WHERE contact_id = ?",
                (primary_id, secondary_id),
            )
            conn.execute("DELETE FROM contacts WHERE id = ?", (secondary_id,))
            conn.commit()
            return True

    def record_confirmed_edit(self, mid: int, original: str, text: str, ts: int) -> None:
        with self._lock, self._connect() as conn:
            conn.execute("UPDATE messages SET body=?, edited_at_ms=? WHERE id=? AND body=? AND edited_at_ms<=?",
                         (text, ts, mid, original, ts))
            conn.commit()

    def reaction_target(self, message_id: int) -> Optional[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT * FROM messages WHERE id=?", (message_id,)).fetchone()
            return dict(row) if row else None

    def record_local_reaction(
        self,
        *,
        message_id: int,
        emoji: str,
        remove: bool = False,
    ) -> Optional[dict[str, Any]]:
        clean_emoji = emoji.strip()
        if not clean_emoji or message_id <= 0:
            return None
        now_ms = int(time.time() * 1000)
        with self._lock, self._connect() as conn:
            m_row = conn.execute("SELECT * FROM messages WHERE id = ?", (message_id,)).fetchone()
            if m_row is None:
                return None
            if m_row["channel"] == "TG":
                conn.execute("DELETE FROM reactions WHERE message_id=? AND is_outgoing=1", (message_id,))
            if remove:
                conn.execute(
                    "DELETE FROM reactions WHERE message_id = ? AND sender = ? AND emoji = ?",
                    (message_id, OUTGOING_SENDER, clean_emoji),
                )
            else:
                conn.execute(
                    """
                    INSERT OR REPLACE INTO reactions(message_id, sender, emoji, is_outgoing, timestamp_ms)
                    VALUES (?, ?, ?, 1, ?)
                    """,
                    (message_id, OUTGOING_SENDER, clean_emoji, now_ms),
                )
            conn.commit()
            return dict(m_row)

    def favorite_descriptors(self, contact_ids: list[int]) -> list[dict[str, str]]:
        """Build stable cross-device favorite keys for Mobile <-> Desktop sync."""
        out: list[dict[str, str]] = []
        with self._lock, self._connect() as conn:
            for cid in contact_ids:
                c = conn.execute("SELECT id, display_name FROM contacts WHERE id = ?", (cid,)).fetchone()
                if not c:
                    continue
                disp = str(c["display_name"] or "").strip()
                ids = conn.execute(
                    "SELECT channel, external_key, conversation_key, phone_or_handle FROM identities WHERE contact_id = ? ORDER BY id ASC",
                    (cid,),
                ).fetchall()
                ch = str(ids[0]["channel"]) if ids else ""
                phone_digits = ""
                fav_key = ""
                for row in ids:
                    p = normalize_phone_digits(str(row["phone_or_handle"] or ""))
                    if len(p) >= 9 and not phone_digits:
                        phone_digits = p
                    ext = str(row["external_key"] or row["conversation_key"] or "").strip()
                    if ext and not fav_key:
                        fav_key = f"{str(row['channel']).lower()}:{ext.lower()}"
                if not fav_key:
                    fav_key = f"name:{disp.lower()}"
                out.append(
                    {
                        "fav_key": fav_key,
                        "channel": ch,
                        "display_name": disp,
                        "phone_digits": phone_digits,
                    }
                )
        return out

    def apply_remote_favorites(self, favorites: list[dict[str, Any]]) -> int:
        """Apply synced favorite states from Spark Gateway onto matching local contacts."""
        if not favorites:
            return 0
        updated = 0
        with self._lock, self._connect() as conn:
            c_rows = conn.execute("SELECT id, display_name, is_pinned FROM contacts").fetchall()
            id_rows = conn.execute(
                "SELECT contact_id, channel, external_key, conversation_key, phone_or_handle FROM identities"
            ).fetchall()
            by_key: dict[str, int] = {}
            by_phone9: dict[str, int] = {}
            by_name: dict[str, int] = {}
            pinned_state: dict[int, bool] = {}
            for c in c_rows:
                cid = int(c["id"])
                pinned_state[cid] = bool(c["is_pinned"])
                nm = str(c["display_name"] or "").strip().lower()
                if nm:
                    by_name[nm] = cid
            for r in id_rows:
                cid = int(r["contact_id"])
                ch = str(r["channel"] or "").strip().lower()
                for k in (r["external_key"], r["conversation_key"]):
                    ks = str(k or "").strip().lower()
                    if ks:
                        by_key[f"{ch}:{ks}"] = cid
                        by_key[ks] = cid
                p = normalize_phone_digits(str(r["phone_or_handle"] or ""))
                if len(p) >= 9:
                    by_phone9[p[-9:]] = cid

            for fav in favorites:
                if not isinstance(fav, dict):
                    continue
                fk = str(fav.get("fav_key") or "").strip().lower()
                pd = normalize_phone_digits(str(fav.get("phone_digits") or ""))
                dn = str(fav.get("display_name") or "").strip().lower()
                want = bool(fav.get("pinned", False))
                cid = by_key.get(fk)
                if cid is None and len(pd) >= 9:
                    cid = by_phone9.get(pd[-9:])
                if cid is None and dn:
                    cid = by_name.get(dn)
                if cid is not None and pinned_state.get(cid) != want:
                    conn.execute("UPDATE contacts SET is_pinned = ? WHERE id = ?", (1 if want else 0, cid))
                    pinned_state[cid] = want
                    updated += 1
            if updated:
                conn.commit()
        return updated

    def get_message_remote_id(self, message_id: int) -> str:
        if message_id <= 0:
            return ""
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT remote_msg_id FROM messages WHERE id = ?", (message_id,)).fetchone()
            return str(row["remote_msg_id"] or "") if row else ""

    def list_pinned_contact_ids(self) -> list[int]:
        with self._lock, self._connect() as conn:
            rows = conn.execute("SELECT id FROM contacts WHERE is_pinned = 1").fetchall()
            return [int(r["id"]) for r in rows]

    def known_remote_ids(self, ids: list[str]) -> set[str]:
        if not ids:
            return set()
        with self._lock, self._connect() as conn:
            return {row[0] for row in conn.execute(
                "SELECT remote_msg_id FROM messages WHERE remote_msg_id IN (" +
                ",".join("?" for _ in ids) + ")", ids
            )}

    def max_message_id(self) -> int:
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT COALESCE(MAX(id), 0) AS mx FROM messages").fetchone()
            return int(row["mx"] or 0) if row else 0

    def list_new_favorite_incoming(self, after_msg_id: int) -> list[dict[str, Any]]:
        """Return newly ingested incoming messages (id > after_msg_id) belonging to pinned/favorite contacts."""
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                """
                SELECT m.id, m.contact_id, m.channel, m.sender, m.body, m.remote_msg_id,
                       m.conversation_key, c.display_name, c.avatar_path
                FROM messages m
                JOIN contacts c ON c.id = m.contact_id
                WHERE m.id > ? AND m.is_outgoing = 0 AND m.is_read_locally = 0
                  AND c.is_pinned = 1 AND c.is_archived = 0
                ORDER BY m.id ASC
                LIMIT 10
                """,
                (after_msg_id,),
            ).fetchall()
            return [dict(r) for r in rows]

    def set_contact_avatar(self, contact_id: int, avatar_path: str) -> None:
        with self._lock, self._connect() as conn:
            conn.execute("UPDATE contacts SET avatar_path = ? WHERE id = ?", (str(avatar_path or ""), contact_id))
            conn.commit()

    def set_message_media(self, message_id: int, media_path: str, width: int, height: int) -> None:
        with self._lock, self._connect() as conn:
            conn.execute(
                "UPDATE messages SET media_path = ?, media_w = ?, media_h = ? WHERE id = ?",
                (str(media_path or ""), int(width), int(height), message_id),
            )
            conn.commit()

    def list_contacts_needing_avatars(self, limit: int = 40) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                """
                SELECT c.id, c.display_name, c.avatar_path,
                       COALESCE(MAX(m.timestamp_ms), c.created_ms) AS last_ts
                FROM contacts c
                LEFT JOIN messages m ON m.contact_id = c.id
                WHERE c.is_archived = 0
                GROUP BY c.id
                ORDER BY c.is_pinned DESC, last_ts DESC
                LIMIT ?
                """,
                (max(1, int(limit)),),
            ).fetchall()
            out: list[dict[str, Any]] = []
            for r in rows:
                cid = int(r["id"])
                ap = str(r["avatar_path"] or "").strip()
                if ap and Path(ap).is_file():
                    continue
                ids = conn.execute(
                    "SELECT channel, external_key, conversation_key FROM identities WHERE contact_id = ? ORDER BY id ASC",
                    (cid,),
                ).fetchall()
                out.append(
                    {
                        "id": cid,
                        "display_name": str(r["display_name"]),
                        "identities": [dict(i) for i in ids],
                    }
                )
            return out

    def pending_signal_messages(self, since_ms: int) -> list[dict[str, Any]]:
        # Signal can send an ordinary caption with no attachment marker.
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                """SELECT id, remote_msg_id, timestamp_ms, body, channel
                   FROM messages WHERE channel = 'SG' AND is_outgoing = 0
                   AND remote_msg_id LIKE 'sg:%' AND timestamp_ms >= ?
                   AND (media_path IS NULL OR media_path = '')
                   AND body NOT LIKE '①%' ORDER BY timestamp_ms DESC""",
                (since_ms,),
            ).fetchall()
            return [dict(row) for row in rows]

    def list_messages_needing_media(self, contact_id: int = 0, limit: int = 30) -> list[dict[str, Any]]:
        media_sql = (
            "((channel = 'WA' AND body LIKE '①%') OR body LIKE '%[Image]%' OR body LIKE '%[Photo]%' OR body LIKE '%Photo%' OR "
            "body LIKE '%Sticker%' OR body LIKE '%🖼%' OR body LIKE '%📷%' OR body LIKE '%💌%' OR "
            "body LIKE '🎥%' OR body LIKE '📹%' OR body LIKE '🎬%' OR body LIKE '[Video]%' OR body = 'Video' OR "
            "body LIKE '%🎤%' OR body LIKE '%🎵%' OR body LIKE '%[Voice]%' OR body LIKE '%[Audio]%' OR "
            "body LIKE 'Voice message%' OR body LIKE 'Voice note%' OR body LIKE 'Audio message%' OR "
            "body LIKE '%[Document]%' OR body LIKE '%[File]%' OR body LIKE '%📄%' OR body LIKE '%📎%')"
        )
        with self._lock, self._connect() as conn:
            if contact_id > 0:
                rows = conn.execute(
                    f"""
                    SELECT id, remote_msg_id, contact_id, channel, conversation_key, sender, body, timestamp_ms
                    FROM messages
                    WHERE contact_id = ? AND (media_path IS NULL OR media_path = '') AND {media_sql}
                    ORDER BY timestamp_ms DESC LIMIT ?
                    """,
                    (contact_id, max(1, int(limit))),
                ).fetchall()
            else:
                rows = conn.execute(
                    f"""
                    SELECT id, remote_msg_id, contact_id, channel, conversation_key, sender, body, timestamp_ms
                    FROM messages
                    WHERE (media_path IS NULL OR media_path = '') AND {media_sql}
                    ORDER BY timestamp_ms DESC LIMIT ?
                    """,
                    (max(1, int(limit)),),
                ).fetchall()
            out: list[dict[str, Any]] = []
            for r in rows:
                ids = conn.execute(
                    "SELECT channel, external_key, conversation_key, phone_or_handle FROM identities WHERE contact_id = ?",
                    (int(r["contact_id"]),),
                ).fetchall()
                out.append({**dict(r), "identities": [dict(i) for i in ids]})
            return out

    def get_snapshot(self, *, active_contact_id: int = 0, thread_limit: int = 120, scoped: bool = False) -> dict[str, Any]:
        """Return compact full UI snapshot (contacts + active thread + counts) in a single SQLite read."""
        with self._lock, self._connect() as conn:
            # All predicates are generated from a validated integer, never user SQL.
            cid = int(active_contact_id)
            scope = f" WHERE contact_id={cid}" if scoped else ""
            contact_scope = f" WHERE id={cid}" if scoped else ""
            c_rows = conn.execute("SELECT * FROM contacts" + contact_scope).fetchall()
            id_rows = conn.execute("SELECT * FROM identities" + scope + " ORDER BY id ASC").fetchall()
            identities_by_cid: dict[int, list[dict[str, Any]]] = {}
            for r in id_rows:
                cid = int(r["contact_id"])
                identities_by_cid.setdefault(cid, []).append(
                    {
                        "id": int(r["id"]),
                        "channel": str(r["channel"]),
                        "conversation_key": str(r["conversation_key"]),
                        "raw_title": str(r["raw_title"]),
                        "phone_or_handle": str(r["phone_or_handle"]),
                        "external_key": str(r["external_key"]),
                    }
                )

            # Aggregate per-contact last message and unread counts
            stats_rows = conn.execute(
                f"""
                SELECT m.contact_id,
                       COUNT(*) AS total_msgs,
                       SUM(CASE WHEN m.is_outgoing = 0 AND m.is_read_locally = 0 THEN 1 ELSE 0 END) AS unread_local,
                       SUM(CASE WHEN m.is_outgoing = 0 AND m.is_read_receipt_sent = 0 THEN 1 ELSE 0 END) AS unacked_remote,
                       SUM(CASE WHEN m.delivery_status = 'queued' THEN 1 ELSE 0 END) AS queued_count,
                       MAX(m.timestamp_ms) AS last_ts
                FROM messages m {scope}
                GROUP BY m.contact_id
                """
            ).fetchall()
            stats_by_cid = {int(r["contact_id"]): r for r in stats_rows}

            last_msg_rows = conn.execute(
                f"""
                SELECT m.*
                FROM messages m
                JOIN (
                  SELECT contact_id, MAX(timestamp_ms) AS max_ts
                  FROM messages {scope}
                  GROUP BY contact_id
                ) latest ON latest.contact_id = m.contact_id AND latest.max_ts = m.timestamp_ms
                ORDER BY m.id ASC
                """
            ).fetchall()
            last_by_cid: dict[int, sqlite3.Row] = {}
            for r in last_msg_rows:
                last_by_cid[int(r["contact_id"])] = r

            # A reply follows the last *received* message, including when the
            # last 120 visible rows are all outgoing or timestamps tie.
            inbound = {int(r['id']): r['channel'] for r in conn.execute(f'''
                SELECT c.id, (SELECT channel FROM messages m
                    WHERE m.contact_id = c.id AND m.is_outgoing = 0
                    ORDER BY timestamp_ms DESC, id DESC LIMIT 1) AS channel
                FROM contacts c {contact_scope}
            ''')}
            contacts: list[dict[str, Any]] = []
            multi_sender_cids = {
                int(r["contact_id"])
                for r in conn.execute(
                    f"""
                    SELECT DISTINCT contact_id
                    FROM messages
                    WHERE is_outgoing = 0 AND TRIM(sender) != '' {('AND contact_id=' + str(cid)) if scoped else ''}
                    GROUP BY contact_id, channel
                    HAVING COUNT(DISTINCT LOWER(TRIM(sender))) >= 2
                    """
                ).fetchall()
            }
            now_ms = int(time.time() * 1000)
            for c in c_rows:
                cid = int(c["id"])
                ids = identities_by_cid.get(cid, [])
                st = stats_by_cid.get(cid)
                last_m = last_by_cid.get(cid)
                if last_m is None and not ids:
                    continue
                last_body = str(last_m["body"]) if last_m is not None else ""
                last_ts = int(last_m["timestamp_ms"]) if last_m is not None else int(c["created_ms"])
                last_ch = str(last_m["channel"]) if last_m is not None else (ids[0]["channel"] if ids else "WA")
                channels = []
                for i in ids:
                    if i["channel"] not in channels:
                        channels.append(i["channel"])
                if last_ch not in channels:
                    channels.append(last_ch)
                disp = str(c["display_name"])
                is_alert = is_transactional_sms_sender(disp, ids, last_body)
                last_sender_s = str(last_m["sender"]) if last_m is not None else ""
                last_out_b = bool(last_m["is_outgoing"]) if last_m is not None else False
                incoming_sms = last_m is not None and last_ch == "SMS" and not last_out_b
                if incoming_sms and _AUTH_HINT.search(last_body) and _AUTH_NUMBER.search(last_body):
                    is_alert = True
                is_group = (
                    any(
                        str(i.get("external_key") or "").lower().endswith("@g.us")
                        or str(i.get("external_key") or "").lower().startswith(("group:", "tg:100"))
                        or str(i.get("conversation_key") or "").lower().startswith(("group:", "tg:100"))
                        for i in ids
                    )
                    or (cid in multi_sender_cids and not is_alert)
                )
                ap = str(c["avatar_path"] or "").strip()
                if ap and not Path(ap).is_file():
                    ap = ""
                contacts.append(
                    {
                        "id": cid,
                        "display_name": disp,
                        "is_group": is_group,
                        "avatar_path": ap,
                        "is_pinned": bool(c["is_pinned"]),
                        "is_archived": bool(c["is_archived"]),
                        "is_hidden": c["visibility_stamp"] > 0,
                        "is_alert": is_alert,
                        "recent_sms": incoming_sms and not last_m["is_read_locally"]
                                      and -30_000 <= now_ms - last_ts <= 15 * 60_000,
                        "channels": channels,
                        "identities": ids,
                        "unread_local": int(st["unread_local"] or 0) if st is not None else 0,
                        "has_unacked_remote": bool((st["unacked_remote"] or 0) > 0) if st is not None else False,
                        "queued_count": int(st["queued_count"] or 0) if st is not None else 0,
                        "last_timestamp_ms": last_ts,
                        "last_channel": last_ch,
                        "last_incoming_channel": inbound.get(cid) or "",
                        "last_sender": last_sender_s,
                        "last_body": last_body,
                        "last_outgoing": last_out_b,
                    }
                )

            contacts.sort(
                key=lambda x: (
                    x["is_hidden"],
                    0 if x["is_pinned"] else 1,
                    -int(x["last_timestamp_ms"]),
                    x["display_name"].lower(),
                )
            )

            target_cid = active_contact_id
            if target_cid <= 0 and contacts:
                non_archived = [c for c in contacts if not c["is_archived"] and not c["is_alert"]]
                target_cid = non_archived[0]["id"] if non_archived else contacts[0]["id"]

            thread_messages: list[dict[str, Any]] = []
            if target_cid > 0:
                m_rows = conn.execute(
                    """
                    SELECT * FROM (
                      SELECT * FROM messages
                      WHERE contact_id = ?
                      ORDER BY timestamp_ms DESC, id DESC
                      LIMIT ?
                    ) sub
                    ORDER BY timestamp_ms ASC, id ASC
                    """,
                    (target_cid, max(20, min(300, int(thread_limit)))),
                ).fetchall()
                msg_ids = [int(r["id"]) for r in m_rows]
                reactions_by_mid: dict[int, list[dict[str, Any]]] = {}
                if msg_ids:
                    placeholders = ",".join("?" for _ in msg_ids)
                    r_rows = conn.execute(
                        f"SELECT message_id, emoji, COUNT(*) AS cnt, MAX(is_outgoing) AS mine "
                        f"FROM reactions WHERE message_id IN ({placeholders}) "
                        f"GROUP BY message_id, emoji ORDER BY MIN(timestamp_ms) ASC",
                        msg_ids,
                    ).fetchall()
                    for rr in r_rows:
                        reactions_by_mid.setdefault(int(rr["message_id"]), []).append(
                            {
                                "emoji": str(rr["emoji"]),
                                "count": int(rr["cnt"]),
                                "mine": bool(rr["mine"]),
                            }
                        )
                for r in m_rows:
                    mid = int(r["id"])
                    thread_messages.append(
                        {
                            "id": mid,
                            "client_message_id": r["client_message_id"] or "",
                            "contact_id": int(r["contact_id"]),
                            "channel": str(r["channel"]),
                            "conversation_key": str(r["conversation_key"]),
                            "sender": str(r["sender"]),
                            "body": str(r["body"]),
                            "timestamp_ms": int(r["timestamp_ms"]),
                            "is_outgoing": bool(r["is_outgoing"]),
                            "is_read_locally": bool(r["is_read_locally"]),
                            "is_read_receipt_sent": bool(r["is_read_receipt_sent"]),
                            "delivery_status": str(r["delivery_status"]),
                            "reply_to_sender": str(r["reply_to_sender"]),
                            "reply_to_text": str(r["reply_to_text"]),
                            "edited_at_ms": int(r["edited_at_ms"]),
                            "is_call": r["channel"] == "WA" and (r["remote_msg_id"] or "").startswith("wa:call:"),
                            "can_edit": can_edit_message(r),
                            "media_path": str(r["media_path"] or ""),
                            "media_w": int(r["media_w"] or 0),
                            "media_h": int(r["media_h"] or 0),
                            "reactions": reactions_by_mid.get(mid, []),
                        }
                    )

            q_row = conn.execute(
                "SELECT COUNT(*) AS c FROM sms_outbox WHERE status IN ('queued','sending')"
            ).fetchone()
            return {
                "contacts": contacts,
                "active_contact_id": target_cid,
                "messages": thread_messages,
                "pending_sms_count": int(q_row["c"]) if q_row else 0,
            }

    def search_messages(self, query: str, limit: int = 30) -> list[dict[str, Any]]:
        q = (query or "").strip()
        if not q:
            return []
        like = f"%{q}%"
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                """
                SELECT m.id, m.contact_id, m.channel, m.sender, m.body, m.timestamp_ms, c.display_name
                FROM messages m
                JOIN contacts c ON c.id = m.contact_id
                WHERE m.body LIKE ? OR c.display_name LIKE ? OR m.sender LIKE ?
                ORDER BY m.timestamp_ms DESC
                LIMIT ?
                """,
                (like, like, like, max(1, min(100, int(limit)))),
            ).fetchall()
            return [
                {
                    "message_id": int(r["id"]),
                    "contact_id": int(r["contact_id"]),
                    "contact_name": str(r["display_name"]),
                    "channel": str(r["channel"]),
                    "sender": str(r["sender"]),
                    "body": str(r["body"]),
                    "timestamp_ms": int(r["timestamp_ms"]),
                }
                for r in rows
            ]
