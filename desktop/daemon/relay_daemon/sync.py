"""Multi-source sync engine for Relay Desktop (`WA` / `SG` / `TG` + Mobile `SMS`).

Synchronizes:
1. `spark-memory` Gateway (`https://memory.thomas.md/api/relay/*`) for 24/7 WhatsApp, Signal,
   Telegram, and cloud-mirrored Mobile SMS + bridge health + Signal reactions.
2. Direct Mobile Peer (`RelayMobilePeerServer` on `razr.mesh` `10.88.50.11:8766` / `10.88.0.102:8766`
   / `127.0.0.1:8766` `adb forward`) for zero-latency incoming & mobile-sent SMS sync + cellular
   `SmsManager` transmission whenever the phone is connected.
3. KDE Connect LAN fallback (`kdeconnect-cli`) + durable offline `sms_outbox` queue that drains
   automatically the moment the mobile connects.
"""

from __future__ import annotations

import base64
import hashlib
import io
import json
import mimetypes
import re
import os
import shutil
import struct
import subprocess
import tempfile
import threading
import time
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, Optional

from .store import RelayDesktopStore, can_edit_message, default_data_dir, normalize_channel, normalize_phone_digits, video_preview_suffix

try:
    from PIL import Image as _PILImage
except Exception:
    _PILImage = None


def _fit_size(w: int, h: int, max_w: int, max_h: int) -> tuple[int, int]:
    scale = min(max_w / w, max_h / h, 1.0)
    return max(1, round(w * scale)), max(1, round(h * scale))


def _encode_premul_rgba(
    raw_bytes: bytes,
    max_w: int,
    max_h: int,
    *,
    square_crop: bool = False,
    layout: Optional[tuple[int, int]] = None,
) -> Optional[tuple[bytes, int, int]]:
    """Return a texture (u16 LE dimensions + premultiplied RGBA8) and layout size."""
    if _PILImage is None or not raw_bytes:
        return None
    try:
        im = _PILImage.open(io.BytesIO(raw_bytes)).convert("RGBA")
        w, h = im.size
        if w <= 0 or h <= 0:
            return None
        if square_crop:
            side = min(w, h)
            x0 = (w - side) // 2
            y0 = (h - side) // 2
            im = im.crop((x0, y0, x0 + side, y0 + side))
            im = im.resize((max_w, max_h), _PILImage.Resampling.LANCZOS)
        else:
            nw, nh = _fit_size(w, h, max_w, max_h)
            if nw != w or nh != h:
                im = im.resize((nw, nh), _PILImage.Resampling.LANCZOS)
        rw, rh = im.size
        # Pillow's RGBa is premultiplied RGBA8, as required by LeanUI.
        header = struct.pack("<HH", rw, rh)
        # Fit both sizes from the original to avoid rounding twice.
        dw, dh = _fit_size(w, h, *layout) if layout else im.size
        return header + im.convert("RGBa").tobytes(), dw, dh
    except Exception:
        return None


# Separate bubble layout from texture pixels. At 160% scale a 260 × 180
# bubble needs 416 × 288 pixels. Two still fit across the 1024px atlas.
_BUBBLE_SIZE = (260, 180)
_PREVIEW_SIZE = (416, 288)


def _image_preview(raw: bytes) -> Optional[tuple[bytes, int, int]]:
    return _encode_premul_rgba(raw, *_PREVIEW_SIZE, layout=_BUBBLE_SIZE)


def _upgrade_previews(media_dir: Path):
    """Refresh old textures from local originals, one file per background sync."""
    for original in media_dir.glob("msg_*.orig.*"):
        preview = original.with_suffix("").with_suffix(".rgba")
        try:
            with preview.open("rb") as stream:
                width, height = struct.unpack("<HH", stream.read(4))
            max_w, max_h = _BUBBLE_SIZE
            if (width == max_w and height <= max_h) or (height == max_h and width <= max_w):
                encoded = _image_preview(original.read_bytes())
                if encoded and len(encoded[0]) > 4 + width * height * 4:
                    with tempfile.TemporaryDirectory(dir=media_dir) as folder:
                        tmp = Path(folder) / preview.name
                        tmp.write_bytes(encoded[0])
                        tmp.replace(preview)
        except (OSError, struct.error):
            pass
        yield


def notification_preview(raw: str) -> str:
    text = " ".join(raw.split())
    if text.startswith("① View-once media"):
        return "View-once media"
    caption = _PHOTO.sub("", text.removeprefix("① ").lstrip() if text.startswith(("① 🖼", "① 📷")) else text)
    if caption != text and caption.lower() in ("", "photo", "image", "sent a photo"):
        return "Photo"
    return caption[:180]


def _notification_icon(avatar_path: str) -> Optional[Path]:
    """Expose the roster's premultiplied RGBA cache as a PNG for desktop notifications."""
    if not avatar_path or _PILImage is None:
        return None
    try:
        source = Path(avatar_path).absolute()
        icon = source.with_suffix(".png")
        if icon.is_file() and icon.stat().st_mtime_ns >= source.stat().st_mtime_ns:
            return icon
        blob = source.read_bytes()
        width, height = struct.unpack("<HH", blob[:4])
        if not width or not height or len(blob) != 4 + width * height * 4:
            return None
        image = _PILImage.frombytes("RGBa", (width, height), blob[4:]).convert("RGBA")
        # A concurrent toast must never see a partially written image.
        with tempfile.TemporaryDirectory(dir=icon.parent) as tmp:
            staged = Path(tmp) / icon.name
            image.save(staged, format="PNG")
            staged.replace(icon)
        return icon
    except (OSError, ValueError, struct.error):
        return None


def _monogram(title: str) -> tuple[str, str]:
    """Match Android's notificationMonogram, including its stable UTF-8 color hash."""
    colors = ("#305CA8", "#884480", "#9B4339", "#526626", "#634AA5", "#08746E", "#995017")
    words = re.findall(r"[^\W_]+", title)
    initials = words[0][0] + words[-1][0] if len(words) > 1 else (words or ["?"])[0][:2]
    value = 0
    for byte in title.strip().encode("utf-8"):
        value = (31 * value + byte) & 0xffff
    return initials.upper()[:2], colors[value % len(colors)]


def _toast_image(directory: Path, title: str, avatar: Optional[Path], photo: Optional[bytes]) -> Optional[Path]:
    """Quickshell has one square image slot. Badge the photo with the conversation identity."""
    if _PILImage is None or (avatar and not photo):
        return avatar
    try:
        from PIL import ImageDraw, ImageFont, ImageOps

        if avatar:
            with _PILImage.open(avatar) as src:
                badge = src.convert("RGBA")
        else:
            initials, color = _monogram(title)
            badge = _PILImage.new("RGBA", (96, 96), color)
            size = 42 if len(initials) > 1 else 54
            try:
                font = ImageFont.truetype(os.environ.get("RELAY_BADGE_FONT", "DejaVuSans-Bold.ttf"), size)
                width = font.getlength(initials)
                if width > 72:
                    font = font.font_variant(size=int(size * 72 / width))
            except OSError:
                font = ImageFont.load_default(size=size)
            ImageDraw.Draw(badge).text((48, 47), initials, anchor="mm", fill="white", font=font)
        image = badge
        if photo:
            with _PILImage.open(io.BytesIO(photo)) as src:
                if src.width * src.height > 24000000:
                    return _toast_image(directory, title, avatar, None)
                src.draft("RGB", (192, 192))
                image = ImageOps.fit(ImageOps.exif_transpose(src).convert("RGB"), (192, 192))
            ss = 4
            hi_ring = _PILImage.new("L", (84 * ss, 84 * ss), 0)
            ImageDraw.Draw(hi_ring).ellipse((1, 1, 84 * ss - 2, 84 * ss - 2), fill=255)
            ring = hi_ring.resize((84, 84), _PILImage.Resampling.LANCZOS)
            white = _PILImage.new("RGB", (84, 84), "white")
            image.paste(white, (108, 108), ring)
            hi_mask = _PILImage.new("L", (76 * ss, 76 * ss), 0)
            ImageDraw.Draw(hi_mask).ellipse((1, 1, 76 * ss - 2, 76 * ss - 2), fill=255)
            mask = hi_mask.resize((76, 76), _PILImage.Resampling.LANCZOS)
            image.paste(badge.resize((76, 76), _PILImage.Resampling.LANCZOS), (112, 112), mask)
        directory.mkdir(mode=0o700, parents=True, exist_ok=True)
        # Keep a bounded set of private thumbnails, including during bursts.
        with tempfile.NamedTemporaryFile(dir=directory, suffix=".png", delete=False) as out:
            image.save(out, format="PNG")
        for old in sorted(directory.glob("*.png"), key=lambda f: f.stat().st_mtime_ns)[:-32]:
            old.unlink(missing_ok=True)
        return Path(out.name)
    except Exception:
        return _toast_image(directory, title, avatar, None) if photo else avatar


_PHOTO = re.compile(r"^(?:🖼️?|📷️?|\[(?:Image|Photo)\])\s*", re.I)


def _photo_key(message: dict[str, Any]) -> str:
    # Never infer a picture by timestamp or preview a view-once attachment.
    body = message["body"].strip()
    if not _PHOTO.match(body) or re.search(r"①|view.once|vue unique", body, re.I):
        return ""
    remote = message.get("remote_msg_id") or ""
    if message.get("channel") == "TG" and re.fullmatch(r"tg:[0-9]+:[0-9]+", remote):
        return remote.replace(":", "_")
    return ""


DEFAULT_GATEWAY_URL = "https://memory.thomas.md"
DEFAULT_PEER_URLS = (
    "http://10.88.50.11:8766",
    "http://10.88.0.102:8766",
    "http://127.0.0.1:8766",
)
INITIAL_LOOKBACK_SEC = 14 * 86400
# The bridge can publish a missed receipt 30 seconds after its timestamp.
WATERMARK_OVERLAP_SEC = 90


def resolve_gateway_token() -> str:
    for env_key in ("RELAY_API_TOKEN", "HINDSIGHT_API_KEY", "SPARK_MEMORY_API_TOKEN"):
        val = os.environ.get(env_key, "").strip()
        if val:
            return val
    for file_key in ("RELAY_API_TOKEN_FILE", "RELAY_TOKEN_FILE", "HINDSIGHT_API_KEY_FILE", "SPARK_MEMORY_API_TOKEN_FILE"):
        p = os.environ.get(file_key, "").strip()
        if p and Path(p).is_file():
            tok = Path(p).read_text(encoding="utf-8").strip()
            if tok:
                return tok
    homes: list[Path] = [Path.home()]
    try:
        import pwd
        real_home = Path(pwd.getpwuid(os.getuid()).pw_dir)
        if real_home not in homes:
            homes.append(real_home)
    except Exception:
        pass
    for home in homes:
        for sub in ("relay", "scribe", "orb"):
            candidate = home / ".config" / sub / "hindsight_api_key"
            if candidate.is_file():
                tok = candidate.read_text(encoding="utf-8").strip()
                if tok:
                    return tok
    return ""


def _is_private_or_local_url(url: str) -> bool:
    try:
        host = (urllib.parse.urlparse(url).hostname or "").lower()
    except Exception:
        return False
    return (
        host in ("localhost", "127.0.0.1", "::1")
        or host.startswith("10.")
        or host.startswith("192.168.")
        or host.endswith(".mesh")
    )


def curl_json(
    url: str,
    *,
    token: str,
    method: str = "GET",
    payload: Optional[dict[str, Any]] = None,
    timeout_sec: float = 8.0,
) -> tuple[int, Any, str]:
    """Execute an authenticated HTTP JSON call via `curl -H @-` without exposing secrets in argv."""
    curl_bin = shutil.which("curl") or "curl"
    cmd = [
        curl_bin,
        "-sS",
        "-m",
        f"{max(1.0, float(timeout_sec)):.1f}",
        "-X",
        method.upper(),
        "-H",
        "@-",
        "-w",
        "\n__HTTP_STATUS__:%{http_code}",
    ]
    if _is_private_or_local_url(url):
        cmd.extend(["--noproxy", "*"])

    headers = [
        "Accept: application/json",
        "User-Agent: RelayDesktop/0.2.0",
    ]
    if token:
        headers.append(f"Authorization: Bearer {token}")

    body_file: Optional[Path] = None
    try:
        if payload is not None:
            headers.append("Content-Type: application/json")
            raw_body = json.dumps(payload, ensure_ascii=False)
            # Pass JSON body via temporary 0600 file when stdin carries headers
            import tempfile
            fd, tmp_name = tempfile.mkstemp(prefix="relay_req_", suffix=".json")
            os.chmod(tmp_name, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                f.write(raw_body)
            body_file = Path(tmp_name)
            cmd.extend(["--data-binary", f"@{tmp_name}"])

        cmd.append(url)
        proc = subprocess.run(
            cmd,
            input="\n".join(headers) + "\n",
            text=True,
            capture_output=True,
            timeout=timeout_sec + 3.0,
        )
        out = proc.stdout or ""
        status_code = 0
        body_str = out
        if "\n__HTTP_STATUS__:" in out:
            body_str, code_part = out.rsplit("\n__HTTP_STATUS__:", 1)
            try:
                status_code = int(code_part.strip())
            except ValueError:
                status_code = 0
        if proc.returncode != 0 and status_code == 0:
            return 0, None, (proc.stderr or "connection_failed").strip()[:200]
        parsed = None
        if body_str.strip():
            try:
                parsed = json.loads(body_str)
            except Exception:
                parsed = None
        err = "" if 200 <= status_code < 300 else (
            str(parsed.get("detail") or parsed.get("error") or "")
            if isinstance(parsed, dict)
            else body_str.strip()[:200] or f"HTTP {status_code}"
        )
        return status_code, parsed, err
    except Exception as exc:
        return 0, None, str(exc)[:200]
    finally:
        if body_file is not None:
            body_file.unlink(missing_ok=True)


class RelaySyncEngine:
    """Coordinates live gateway sync, direct mobile peer SMS sync, and outbox delivery."""

    def __init__(
        self,
        store: RelayDesktopStore,
        *,
        gateway_url: Optional[str] = None,
        token: Optional[str] = None,
        peer_urls: Optional[list[str]] = None,
        http_fn: Any = None,
    ) -> None:
        self.store = store
        self.gateway_url = (
            gateway_url
            or os.environ.get("RELAY_GATEWAY_URL")
            or os.environ.get("HINDSIGHT_API_URL")
            or DEFAULT_GATEWAY_URL
        ).rstrip("/")
        self._notification_lock = threading.Lock()
        self._notification_target = None
        self._last_launch = float("-inf")
        self._explicit_token = token
        env_peers = (
            os.environ.get("RELAY_MOBILE_PEER_URLS", "").strip()
            or os.environ.get("RELAY_MOBILE_PEERS", "").strip()
        )
        if peer_urls is not None:
            self.peer_urls = [u.rstrip("/") for u in peer_urls if u.strip()]
        elif env_peers:
            self.peer_urls = [u.strip().rstrip("/") for u in env_peers.split(",") if u.strip()]
        else:
            self.peer_urls = list(DEFAULT_PEER_URLS)
        self._http = http_fn or curl_json
        self._sms_lock = threading.Lock()
        self._sync_lock = threading.Lock()
        self._preview_upgrades = _upgrade_previews(default_data_dir() / "media")
        self._wa_replay_cursor = 0
        self._wa_replay_due = 0
        self.bridges: list[dict[str, Any]] = [
            {"channel": "WA", "label": "WhatsApp", "status": "unknown", "connected": False, "detail": "Syncing…"},
            {"channel": "SG", "label": "Signal", "status": "unknown", "connected": False, "detail": "Syncing…"},
            {"channel": "TG", "label": "Telegram", "status": "unknown", "connected": False, "detail": "Syncing…"},
            {"channel": "SMS", "label": "Mobile SMS", "status": "standby", "connected": False, "detail": "Checking Razr…"},
        ]
        self.mobile_peer_active_url: str = ""
        self.kdeconnect_device_id: str = ""
        self.kdeconnect_device_name: str = ""
        self.last_sync_ms: int = 0
        self.last_error: str = ""

    @property
    def token(self) -> str:
        if self._explicit_token is not None:
            return self._explicit_token
        return resolve_gateway_token()

    @staticmethod
    def _ensure_adb_usb_forward() -> bool:
        """If an Android device is plugged in over USB, ensure `adb forward tcp:8766 tcp:8766` is active."""
        if os.environ.get("RELAY_DISABLE_ADB_FORWARD", "").strip() == "1":
            return False
        adb_bin = shutil.which("adb")
        if not adb_bin:
            return False
        try:
            devs = subprocess.run(
                [adb_bin, "devices"],
                text=True,
                capture_output=True,
                timeout=1.5,
            )
            if devs.returncode != 0:
                return False
            has_device = any(
                "\tdevice" in ln
                for ln in (devs.stdout or "").splitlines()[1:]
                if ln.strip()
            )
            if not has_device:
                return False
            fwd = subprocess.run(
                [adb_bin, "forward", "tcp:8766", "tcp:8766"],
                text=True,
                capture_output=True,
                timeout=1.5,
            )
            return fwd.returncode == 0
        except Exception:
            return False

    def _probe_mobile_peer(self, token: str, extra_url: str = "") -> Optional[dict[str, Any]]:
        candidates: list[str] = []
        if self.mobile_peer_active_url:
            candidates.append(self.mobile_peer_active_url)
        if extra_url and extra_url.rstrip("/") not in candidates:
            candidates.append(extra_url.rstrip("/"))
        for u in self.peer_urls:
            if u not in candidates:
                candidates.append(u)
        tried_adb_forward = False
        for base in candidates:
            if "127.0.0.1:8766" in base and not tried_adb_forward:
                tried_adb_forward = True
                self._ensure_adb_usb_forward()
            code, data, _ = self._http(
                f"{base}/relay/peer/status",
                token=token,
                method="GET",
                timeout_sec=1.4,
            )
            if code == 200 and isinstance(data, dict) and data.get("ok"):
                self.mobile_peer_active_url = base
                return {**data, "url": base}
        self.mobile_peer_active_url = ""
        return None

    def _probe_kdeconnect(self) -> Optional[tuple[str, str]]:
        if os.environ.get("RELAY_DISABLE_KDECONNECT", "").strip() == "1":
            return None
        kde_bin = shutil.which("kdeconnect-cli")
        if not kde_bin:
            return None
        env = dict(os.environ)
        uid = os.getuid()
        bus_path = f"/run/user/{uid}/bus"
        if "DBUS_SESSION_BUS_ADDRESS" not in env and Path(bus_path).exists():
            env["DBUS_SESSION_BUS_ADDRESS"] = f"unix:path={bus_path}"
        try:
            proc = subprocess.run(
                [kde_bin, "-a", "--id-name-only"],
                env=env,
                text=True,
                capture_output=True,
                timeout=2.0,
            )
            if proc.returncode != 0:
                return None
            for line in (proc.stdout or "").splitlines():
                t = line.strip()
                if not t:
                    continue
                parts = t.split(" ", 1)
                dev_id = parts[0].strip()
                dev_name = parts[1].strip() if len(parts) > 1 else "Mobile"
                if dev_id:
                    self.kdeconnect_device_id = dev_id
                    self.kdeconnect_device_name = dev_name
                    return dev_id, dev_name
        except Exception:
            pass
        self.kdeconnect_device_id = ""
        self.kdeconnect_device_name = ""
        return None

    def _recover_late_whatsapp(self, token: str, now: int) -> int:
        # Phone history preserves the original message time, which can fall well
        # behind the live cursor. Scan one page per poll without moving that cursor.
        if now < self._wa_replay_due:
            return 0
        since = self._wa_replay_cursor or max(0, now - 86400)
        code, page, _ = self._http(
            f"{self.gateway_url}/api/relay/messages?since={since}&limit=500",
            token=token, method="GET", timeout_sec=5.0,
        )
        if code != 200 or not isinstance(page, list):
            self._wa_replay_due = now + 60
            return 0
        rows = [r for r in page if isinstance(r, dict)]
        candidates = [r for r in rows if r.get("channel") == "WA" and r.get("msg_id")
                    and str(r.get("chat_jid") or "").endswith(("@lid", "@s.whatsapp.net"))
                    and not (r.get("reaction_target_ts") or r.get("edited_target_ts"))
                    and (not r.get("from_me") or str(r["msg_id"]).startswith("wa:call:"))]
        known = self.store.known_remote_ids([r["msg_id"] for r in candidates])
        inserted = sum(self.store.ingest_remote_message(r) for r in candidates
                       if r["msg_id"] not in known or str(r["msg_id"]).startswith("wa:call:"))
        newest = max((int(r.get("ts_unix") or 0) for r in rows), default=0)
        # Re-read the boundary second when a full page may split a batch.
        if len(page) == 500 and newest > since:
            self._wa_replay_cursor = max(since + 1, newest - 1)
        else:
            self._wa_replay_cursor = 0
            self._wa_replay_due = now + 600
        return inserted

    def _sync_reads(self, token: str) -> None:
        rows = self.store.read_sync_rows()
        for start in range(0, len(rows), 500):
            batch = rows[start:start + 500]
            sent = [mid for mid, pending in batch if pending]
            check = [mid for mid, pending in batch if not pending]
            code, data, _ = self._http(
                f"{self.gateway_url}/api/relay/reads", method="POST", token=token,
                payload={"read": sent, "check": check}, timeout_sec=4.0)
            if code != 200 or not isinstance(data, dict) or not isinstance(data.get("read"), list):
                return
            matches = {mid for mid in data["read"] if isinstance(mid, str)}
            self.store.apply_read_sync(sent, [mid for mid in check if mid in matches])

    def sync_once(self, *, lookback_24h: bool = False, wait: bool = True) -> dict[str, Any]:
        if not self._sync_lock.acquire(blocking=wait):
            return {"ok": True, "skipped": True}
        try:
            tok = self.token
            now_sec = int(time.time())
            inserted_count = 0
            gateway_sms_bridge: Optional[dict[str, Any]] = None

            # 1. Gateway bridge health + WA/TG/SG/SMS incremental message pull
            if tok and self.gateway_url:
                st_code, st_data, st_err = self._http(
                    f"{self.gateway_url}/api/relay/bridges/status",
                    token=tok,
                    method="GET",
                    timeout_sec=6.0,
                )
                core_bridges: list[dict[str, Any]] = []
                if st_code == 200 and isinstance(st_data, dict):
                    for b in st_data.get("bridges") or []:
                        if not isinstance(b, dict):
                            continue
                        if str(b.get("channel") or "").upper() == "SMS":
                            gateway_sms_bridge = b
                        else:
                            core_bridges.append(
                                {
                                    "channel": str(b.get("channel") or ""),
                                    "label": str(b.get("label") or b.get("channel") or ""),
                                    "status": str(b.get("status") or ""),
                                    "connected": bool(b.get("connected", False)),
                                    "detail": str(b.get("detail") or ""),
                                }
                            )
                    self.last_error = ""
                elif st_err:
                    self.last_error = st_err

                raw_since = int(self.store.get_meta("gateway_since_unix", "0") or "0")
                if raw_since <= 0:
                    query_since = max(0, now_sec - INITIAL_LOOKBACK_SEC)
                elif lookback_24h:
                    query_since = max(0, raw_since - 86400)
                else:
                    query_since = max(0, raw_since - WATERMARK_OVERLAP_SEC)

                # Paginate up to 3 pages (1500 messages) on initial/backfill sync so recent 14d history is complete
                prev_max_id = self.store.max_message_id()
                cursor_since = query_since
                max_seen_ts = raw_since
                for _ in range(3):
                    m_code, m_data, m_err = self._http(
                        f"{self.gateway_url}/api/relay/messages?since={cursor_since}&limit=500",
                        token=tok,
                        method="GET",
                        timeout_sec=10.0,
                    )
                    if m_code != 200 or not isinstance(m_data, list):
                        if m_err:
                            self.last_error = m_err
                        break
                    if not m_data:
                        break
                    page_max = cursor_since
                    for item in m_data:
                        if isinstance(item, dict):
                            ts_u = int(item.get("ts_unix") or 0)
                            if ts_u > page_max:
                                page_max = ts_u
                            if self.store.ingest_remote_message(item):
                                inserted_count += 1
                    if page_max > max_seen_ts:
                        max_seen_ts = page_max
                    if len(m_data) < 500 or page_max <= cursor_since:
                        break
                    cursor_since = page_max

                if max_seen_ts > raw_since:
                    self.store.set_meta("gateway_since_unix", str(max_seen_ts))

                if raw_since > 0 and not lookback_24h:
                    inserted_count += self._recover_late_whatsapp(tok, now_sec)

                # Sync shared Mobile <-> Desktop favorites (pull remote + backfill local pinned)
                f_code, f_data, _ = self._http(
                    f"{self.gateway_url}/api/relay/favorites",
                    token=tok,
                    method="GET",
                    timeout_sec=5.0,
                )
                if f_code == 200 and isinstance(f_data, dict) and isinstance(f_data.get("favorites"), list):
                    remote_favs = f_data["favorites"]
                    self.store.apply_remote_favorites(remote_favs)
                    remote_keys = {
                        str(f.get("fav_key") or "").strip().lower()
                        for f in remote_favs
                        if isinstance(f, dict)
                    }
                    pinned_ids = self.store.list_pinned_contact_ids()
                    if pinned_ids:
                        missing_cids = []
                        for cid in pinned_ids:
                            descs = self.store.favorite_descriptors([cid])
                            if any(str(d.get("fav_key") or "").strip().lower() not in remote_keys for d in descs):
                                missing_cids.append(cid)
                        if missing_cids:
                            self.push_favorites(missing_cids, True)

                self._sync_reads(tok)

                # Desktop notifications ONLY for Favorites (skip initial cold backfill)
                if raw_since > 0 and inserted_count > 0 and prev_max_id > 0:
                    self._notify_new_favorites(prev_max_id, tok)

                # Background avatar & inline media thumbnail sync (non-fatal)
                self._sync_avatars(tok)
                self._sync_media_thumbnails(tok)
                next(self._preview_upgrades, None)
            else:
                core_bridges = [b for b in self.bridges if b.get("channel") != "SMS"]

            # 2. Direct Mobile Peer SMS sync (incoming SMS + SMS sent directly from the mobile!)
            advertised_mesh = str((gateway_sms_bridge or {}).get("mesh_url") or "")
            peer_info = self._probe_mobile_peer(tok, extra_url=advertised_mesh) if tok else None
            kde_info = None if peer_info else self._probe_kdeconnect()

            if peer_info is not None:
                peer_base = str(peer_info["url"])
                peer_since_ms = int(self.store.get_meta("peer_sms_since_ms", "0") or "0")
                q_since_ms = (
                    max(0, peer_since_ms - 30_000)
                    if (peer_since_ms > 0 and not lookback_24h)
                    else max(0, (now_sec - INITIAL_LOOKBACK_SEC) * 1000)
                )
                p_code, p_data, _ = self._http(
                    f"{peer_base}/relay/peer/messages?since_ms={q_since_ms}&channel=SMS&limit=300",
                    token=tok,
                    method="GET",
                    timeout_sec=5.0,
                )
                if p_code == 200 and isinstance(p_data, dict):
                    p_msgs = p_data.get("messages") or []
                    max_ms = peer_since_ms
                    for pm in p_msgs:
                        if isinstance(pm, dict):
                            tms = int(pm.get("ts_ms") or (int(pm.get("ts_unix") or 0) * 1000))
                            if tms > max_ms:
                                max_ms = tms
                            if self.store.ingest_remote_message(pm):
                                inserted_count += 1
                    if max_ms > peer_since_ms:
                        self.store.set_meta("peer_sms_since_ms", str(max_ms))
                # Direct peer-to-peer favorites sync with Razr (works even if Spark gateway hasn't enabled /api/relay/favorites)
                self._last_peer_base = peer_base
                code, data, _ = self._http(
                    f"{peer_base}/relay/peer/visibility", token=tok, method="POST",
                    payload=self.store.visibility(), timeout_sec=4.0,
                )
                if code == 200 and isinstance(data, dict) and isinstance(data.get("visibility"), dict):
                    self.store.visibility(data["visibility"])
                pf_code, pf_data, _ = self._http(
                    f"{peer_base}/relay/peer/favorites",
                    token=tok,
                    method="GET",
                    timeout_sec=4.0,
                )
                if pf_code == 200 and isinstance(pf_data, dict) and isinstance(pf_data.get("favorites"), list):
                    self.store.apply_remote_favorites(pf_data["favorites"])

            # 3. Drain any locally queued Desktop -> Mobile SMS outbox jobs if mobile is now connected!
            drained = self.drain_pending_sms_outbox(
                peer_info=peer_info,
                kde_info=kde_info,
                gateway_sms_bridge=gateway_sms_bridge,
            )

            # 4. Assemble unified 4-channel bridge health status (WA, SG, TG, SMS)
            pending_q = len(self.store.list_pending_sms_outbox())
            if peer_info is not None and bool(peer_info.get("sms_ready", True)):
                dev_label = str(peer_info.get("device") or "Razr 60 Ultra")
                sms_bridge = {
                    "channel": "SMS",
                    "label": "Mobile SMS",
                    "status": "connected",
                    "connected": True,
                    "transport": "mobile_peer",
                    "detail": f"Connected ({dev_label} · Direct Mesh)",
                }
            elif kde_info is not None:
                sms_bridge = {
                    "channel": "SMS",
                    "label": "Mobile SMS",
                    "status": "connected",
                    "connected": True,
                    "transport": "kdeconnect",
                    "detail": f"Connected ({kde_info[1]} · KDE Connect)",
                }
            elif gateway_sms_bridge is not None and bool(gateway_sms_bridge.get("connected")):
                sms_bridge = {
                    "channel": "SMS",
                    "label": "Mobile SMS",
                    "status": "connected",
                    "connected": True,
                    "transport": "gateway",
                    "detail": str(gateway_sms_bridge.get("detail") or "Connected via Relay Gateway"),
                }
            else:
                q_suffix = f" · {pending_q} SMS queued" if pending_q > 0 else " · auto-sends on connect"
                sms_bridge = {
                    "channel": "SMS",
                    "label": "Mobile SMS",
                    "status": "standby",
                    "connected": False,
                    "transport": "queued",
                    "detail": f"Mobile standby{q_suffix}",
                }

            if core_bridges:
                self.bridges = [*core_bridges, sms_bridge]
            else:
                self.bridges = [
                    *[b for b in self.bridges if b.get("channel") != "SMS"],
                    sms_bridge,
                ]
            self.last_sync_ms = int(time.time() * 1000)
            return {
                "ok": True,
                "inserted": inserted_count,
                "drained_sms": drained,
                "sms_connected": bool(sms_bridge["connected"]),
                "bridges": self.bridges,
            }
        finally:
            self._sync_lock.release()

    def _send_sms_via_kdeconnect(self, dev_id: str, to_phone: str, text: str) -> tuple[bool, str]:
        kde_bin = shutil.which("kdeconnect-cli")
        if not kde_bin:
            return False, "kdeconnect-cli not installed"
        env = dict(os.environ)
        uid = os.getuid()
        bus_path = f"/run/user/{uid}/bus"
        if "DBUS_SESSION_BUS_ADDRESS" not in env and Path(bus_path).exists():
            env["DBUS_SESSION_BUS_ADDRESS"] = f"unix:path={bus_path}"
        try:
            proc = subprocess.run(
                [kde_bin, "-d", dev_id, "--send-sms", text, "--destination", to_phone],
                env=env,
                text=True,
                capture_output=True,
                timeout=8.0,
            )
            if proc.returncode == 0:
                return True, ""
            return False, (proc.stderr or proc.stdout or "kdeconnect send failed").strip()[:160]
        except Exception as exc:
            return False, str(exc)[:160]

    def drain_pending_sms_outbox(self, **kwargs):
        with self._sms_lock:
            return self._drain_sms(**kwargs)

    def _drain_sms(
        self,
        *,
        peer_info: Optional[dict[str, Any]] = None,
        kde_info: Optional[tuple[str, str]] = None,
        gateway_sms_bridge: Optional[dict[str, Any]] = None,
    ) -> int:
        pending = self.store.list_pending_sms_outbox()
        if not pending:
            return 0
        tok = self.token
        peer = peer_info if peer_info is not None else (self._probe_mobile_peer(tok) if tok else None)
        kde = kde_info if (kde_info is not None or peer is not None) else self._probe_kdeconnect()
        gw_online = bool((gateway_sms_bridge or {}).get("connected"))
        drained = 0

        for job in pending:
            cid = str(job["client_msg_id"])
            to_phone = str(job["to_phone"])
            chat_name = str(job["chat_name"])
            body = str(job["body"])

            delegated = bool(job.get("remote_outbox_id")) or str(job.get("transport", "")).startswith("gateway")
            # 1. Direct Mobile Peer (preferred: immediate SmsManager confirmation)
            if not delegated and peer is not None and bool(peer.get("sms_ready", True)):
                self.store.update_sms_outbox_status(cid, status="sending", transport="mobile_peer")
                code, data, err = self._http(
                    f"{peer['url']}/relay/peer/sms/send",
                    token=tok,
                    method="POST",
                    payload={
                        "phone": to_phone,
                        "chat_name": chat_name,
                        "text": body,
                        "client_msg_id": cid,
                    },
                    timeout_sec=10.0,
                )
                if code == 200 and isinstance(data, dict) and data.get("ok"):
                    self.store.update_sms_outbox_status(cid, status="sent", transport="mobile_peer")
                    drained += 1
                    continue

                self.store.update_sms_outbox_status(cid, status="unconfirmed", transport="mobile_peer")
                continue
            # 2. KDE Connect LAN fallback
            if kde is not None and not delegated:
                self.store.update_sms_outbox_status(cid, status="sending", transport="kdeconnect")
                ok, _ = self._send_sms_via_kdeconnect(kde[0], to_phone, body)
                if ok:
                    self.store.update_sms_outbox_status(cid, status="sent", transport="kdeconnect")
                    drained += 1
                    continue

                self.store.update_sms_outbox_status(cid, status="unconfirmed", transport="kdeconnect")
                continue
            # 3. Spark Gateway SMS outbox when gateway hasn't received it yet
            if tok and self.gateway_url and (gw_online or not job.get("remote_outbox_id")):
                self.store.update_sms_outbox_status(cid, status="sending", transport="gateway")
                code, data, _ = self._http(
                    f"{self.gateway_url}/api/relay/send",
                    token=tok,
                    method="POST",
                    payload={
                        "channel": "SMS",
                        "phone_or_handle": to_phone,
                        "raw_title": chat_name,
                        "text": body,
                        "client_msg_id": cid,
                        "wait_delivery_sec": 2.0 if gw_online else 0.0,
                    },
                    timeout_sec=10.0,
                )
                if code == 200 and isinstance(data, dict) and data.get("ok"):
                    # Once delegated, only query this gateway queue by its stable key.
                    rem_id = str(data.get("msg_id") or "")
                    if not data.get("queued", True) or data.get("delivery_status") == "sent":
                        self.store.update_sms_outbox_status(
                            cid, status="sent", transport="gateway", remote_outbox_id=rem_id
                        )
                        drained += 1
                    else:
                        self.store.update_sms_outbox_status(
                            cid, status="queued", transport="gateway_queued", remote_outbox_id=rem_id
                        )
                elif code in (400, 401, 403, 422):
                    self.store.update_sms_outbox_status(cid, status="queued", transport="rejected")
        return drained

    def send_message(
        self,
        *,
        contact_id: int = 0,
        channel: str,
        to_target: str = "",
        chat_name: str = "",
        text: str,
        reply_to_sender: str = "",
        reply_to_text: str = "",
        reply_to_message_id: int = 0,
        mentions: list[dict] | None = None,
        client_message_id: str = "",
    ) -> dict[str, Any]:
        ch = normalize_channel(channel)
        clean_text = (text or "").strip()
        if not clean_text:
            return {"ok": False, "error": "Message text is required"}

        tok = self.token
        if ch in ("WA", "TG", "SG"):
            # Resolve contact metadata before sending via Spark bridge
            id_entry = self.store.recipient(contact_id, ch) if contact_id else {}
            contact = id_entry
            chat_jid = (
                to_target.strip()
                or (str(id_entry.get("external_key") or id_entry.get("conversation_key")) if id_entry else "")
            )
            phone_or_handle = (
                str(id_entry.get("phone_or_handle") or "")
                if id_entry
                else normalize_phone_digits(to_target)
            )
            raw_title = chat_name.strip() or (str(contact["display_name"]) if contact else to_target.strip())

            if not tok:
                return {"ok": False, "error": "Relay gateway token not configured"}
            reply_remote_id = self.store.get_message_remote_id(int(reply_to_message_id or 0))
            code, data, err = self._http(
                f"{self.gateway_url}/api/relay/send",
                token=tok,
                method="POST",
                payload={
                    **({"client_message_id": client_message_id} if client_message_id else {}),
                    "channel": ch,
                    "chat_jid": chat_jid,
                    "phone_or_handle": phone_or_handle,
                    "raw_title": raw_title,
                    "text": clean_text,
                    "reply_to_sender": reply_to_sender.strip(),
                    "reply_to_text": reply_to_text.strip()[:240],
                    "reply_to_msg_id": reply_remote_id,
                    **({"signal_mentions" if ch == "SG" else "mentions": mentions} if mentions else {}),
                },
                timeout_sec=18.0,
            )
            if code != 200 or not isinstance(data, dict) or not data.get("ok"):
                return {"ok": False, "offline": code == 0 and err.startswith(("curl: (5)", "curl: (6)", "curl: (7)")),
                        "unconfirmed": code not in (400,401,403,413,422), "error": err or f"Gateway {ch} send failed"}
            # Some bridges acknowledge a send without a message ID. Never
            # reuse the same UNIQUE remote ID for every such acknowledgement.
            gateway_id = str(data.get('msg_id') or '').strip()
            rem_id = f"{ch.lower()}:out:{gateway_id}" if gateway_id else ""
            rec = self.store.record_local_outgoing(
                client_message_id=client_message_id,
                contact_id=contact_id if contact_id > 0 else None,
                channel=ch,
                to_target=str(data.get("chat_jid") or chat_jid or raw_title),
                chat_name=raw_title,
                body=clean_text,
                delivery_status="sent",
                remote_msg_id=rem_id,
                reply_to_sender=reply_to_sender,
                reply_to_text=reply_to_text,
            )
            return {
                "ok": True,
                "channel": ch,
                "queued": False,
                "delivery_status": "sent",
                "contact_id": rec["contact_id"],
                "message_row_id": rec["message_row_id"],
            }

        # Channel == SMS: send immediately via Mobile if connected, else queue in durable outbox!
        rec = self.store.record_local_outgoing(
            contact_id=contact_id if contact_id > 0 else None,
            channel="SMS",
            to_target=to_target,
            chat_name=chat_name,
            body=clean_text,
            delivery_status="queued",
            reply_to_sender=reply_to_sender,
            reply_to_text=reply_to_text,
        )
        phone = rec["phone_or_handle"] or rec["conversation_key"]
        digits = normalize_phone_digits(phone)
        dest_phone = phone if phone.startswith("+") else (f"+{digits}" if len(digits) >= 10 else phone)
        client_msg_id = "desk_sms_" + hashlib.sha256(
            f"{rec['message_row_id']}|{dest_phone}|{rec['timestamp_ms']}|{clean_text}".encode("utf-8")
        ).hexdigest()[:20]
        self.store.enqueue_local_sms_outbox(
            client_msg_id=client_msg_id,
            message_row_id=rec["message_row_id"],
            contact_id=rec["contact_id"],
            to_phone=dest_phone,
            chat_name=rec["display_name"],
            body=clean_text,
        )
        drained = self.drain_pending_sms_outbox()
        sent_now = drained > 0 and not any(
            j["client_msg_id"] == client_msg_id for j in self.store.list_pending_sms_outbox()
        )
        return {
            "ok": True,
            "channel": "SMS",
            "queued": not sent_now,
            "delivery_status": "sent" if sent_now else "queued",
            "contact_id": rec["contact_id"],
            "message_row_id": rec["message_row_id"],
            "client_msg_id": client_msg_id,
        }

    def _http_bytes(
        self, url: str, token: str, timeout_sec: float = 6.0, *, limit: int = 64 * 1024 * 1024,
    ) -> Optional[bytes]:
        if self._http is not curl_json:
            return None
        try:
            req = urllib.request.Request(url, method="GET")
            req.add_header("User-Agent", "RelayDesktop/0.2")
            if token:
                req.add_header("Authorization", f"Bearer {token}")
            with urllib.request.urlopen(req, timeout=timeout_sec) as resp:
                if 200 <= resp.status < 300:
                    data = resp.read(limit + 1)
                    length = resp.headers.get("Content-Length")
                    if length is not None and int(length) != len(data):
                        return None
                    return data if len(data) <= limit else None
        except Exception:
            return None
        return None

    def _fetch_avatar(self, cid: int, channel: str, jid: str, name: str,
                      token: str, timeout: float) -> Optional[Path]:
        query = urllib.parse.urlencode({"channel": channel, "chat_jid": jid, "name": name})
        raw = self._http_bytes(f"{self.gateway_url}/api/relay/avatar?{query}", token,
                               timeout_sec=timeout, limit=2 * 1024 * 1024)
        encoded = _encode_premul_rgba(raw, 76, 76, square_crop=True) if raw else None
        if not encoded:
            return None
        path = default_data_dir() / "avatars" / f"contact_{cid}.rgba"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(encoded[0])
        self.store.set_contact_avatar(cid, str(path))
        return path

    def _sync_avatars(self, tok: str) -> None:
        if _PILImage is None or not tok or self._http is not curl_json:
            return
        if not hasattr(self, "_avatar_miss_until"):
            self._avatar_miss_until: dict[int, float] = {}
        now = time.time()
        fetched = 0
        for c in self.store.list_contacts_needing_avatars(limit=30):
            if fetched >= 10:
                break
            cid = int(c["id"])
            if self._avatar_miss_until.get(cid, 0.0) > now:
                continue
            name = str(c["display_name"] or "").strip()
            ids = c.get("identities") or []
            # Prefer TG / SG / WA identity for Spark avatar lookup
            ch = ""
            jid = ""
            for pref in ("TG", "SG", "WA"):
                m = next((i for i in ids if str(i.get("channel") or "").upper() == pref), None)
                if m:
                    ch = pref
                    jid = str(m.get("external_key") or m.get("conversation_key") or "").strip()
                    break
            if self._fetch_avatar(cid, ch, jid, name, tok, 5.0):
                fetched += 1
                continue
            self._avatar_miss_until[cid] = now + 600.0

    def _save_video(self, mid: int, raw: bytes, mime: str = "video/mp4") -> None:
        ext = {"video/webm": ".webm", "video/quicktime": ".mov", "video/x-matroska": ".mkv",
               "video/3gpp": ".3gp"}.get(mime.split(";")[0], ".mp4")
        ext = video_preview_suffix(raw[:12]) or ext
        path = default_data_dir() / "media" / f"msg_{mid}{ext}"
        path.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
            try:
                tmp.write(raw)
                tmp.close()
                os.replace(tmp.name, path)
            finally:
                Path(tmp.name).unlink(missing_ok=True)
        self.store.set_message_media(mid, str(path), 0, 0)

    def _save_voice(self, mid: int, raw: bytes) -> None:
        path = default_data_dir() / "media" / f"voice_{mid}.audio"
        path.write_bytes(raw)
        self.store.set_message_media(mid, str(path), 0, 0)

    @staticmethod
    def _signal_archive_id(remote_id: str) -> str:
        parts = remote_id.split(":")
        if len(parts) != 3 or parts[0] != "sg" or parts[1] == "out":
            return ""
        chat = re.sub(r"[^A-Za-z0-9_-]+", "", parts[1])[:24] or "0"
        msg = re.sub(r"[^A-Za-z0-9_-]+", "", parts[2])[:32]
        return f"sg_{chat}_{msg}" if msg else ""

    def _sync_media_thumbnails(self, tok: str) -> None:
        if not tok or self._http is not curl_json:
            return
        pending = self.store.list_messages_needing_media(limit=30)
        # Check for late uploads even if there are no marked attachments.
        now = time.monotonic()
        scan_signal = now >= getattr(self, "_next_signal_scan", 0)
        if not pending and not scan_signal:
            return
        media_dir = default_data_dir() / "media"
        media_dir.mkdir(parents=True, exist_ok=True)
        # Signal and Telegram use a deterministic archive key. Fetch directly even
        # when the message predates the gateway's most recent archive page.
        remaining = []
        attempted = 0
        if not hasattr(self, "_media_retry"):
            self._media_retry = {}
        for m in pending:
            body = str(m["body"]).strip().lower()
            m["voice"] = body.startswith(("🎤", "🎵", "[voice]", "[audio]", "voice message", "voice note", "audio message"))
            m["video"] = body.startswith(("🎥", "📹", "🎬", "[video]")) or body == "video"
            # WhatsApp videos and private receipts have provider IDs. Fetch
            # directly even when the list page has moved past a late upload.
            once = body.startswith("①")
            if m["channel"] == "WA" and (once or m["video"]):
                mid = int(m["id"])
                remote_id = str(m.get("remote_msg_id") or "")
                if not remote_id or attempted >= 5 or now < self._media_retry.get(mid, 0):
                    continue
                attempted += 1
                arc_id = urllib.parse.quote(remote_id, safe="")
                raw = self._http_bytes(f"{self.gateway_url}/api/media-archive/items/{arc_id}/bytes",
                                       tok, timeout_sec=30)
                if raw and (raw[4:8] == b"ftyp" or raw.startswith(b"\x1aE\xdf\xa3")):
                    self._save_video(mid, raw)
                    self._media_retry.pop(mid, None)
                    continue
                preview = (_encode_premul_rgba(raw, 260, 180) if once else _image_preview(raw)) if raw else None
                if preview:
                    blob, width, height = preview
                    suffix = ".rgba" if once else ".poster.rgba"
                    path = media_dir / f"msg_{mid}{suffix}"
                    path.write_bytes(blob)
                    self.store.set_message_media(mid, str(path), width, height)
                    self._media_retry.pop(mid, None)
                else:
                    self._media_retry[mid] = now + (90 if time.time() - m["timestamp_ms"]/1000 < 600 else 3600)
                continue
            remote = str(m.get("remote_msg_id") or "").split(":")
            if (m["voice"] or m["video"]) and len(remote) >= 3 and remote[0] in ("tg", "sg") and remote[1] != "out":
                if attempted >= 5 or now < self._media_retry.get(m["id"], 0):
                    continue
                attempted += 1
                channel, chat, msg = remote[:3]
                if channel == "sg":
                    key = self._signal_archive_id(":".join(remote[:3]))
                else:
                    key = f"{channel}_{chat}_{msg}"
                arc_id = urllib.parse.quote(key, safe="")
                raw = self._http_bytes(f"{self.gateway_url}/api/media-archive/items/{arc_id}/bytes", tok, timeout_sec=30 if m["video"] else 8)
                if raw:
                    (self._save_video if m["video"] else self._save_voice)(int(m["id"]), raw)
                    self._media_retry.pop(m["id"], None)
                else:
                    self._media_retry[m["id"]] = now + 90
                continue
            remaining.append(m)
        pending = remaining
        signal_rows = []
        if scan_signal:
            self._next_signal_scan = now + 30
            signal_rows = self.store.pending_signal_messages((int(time.time()) - INITIAL_LOOKBACK_SEC) * 1000)
        if not pending and not signal_rows:
            return
        oldest_ms = min(int(m["timestamp_ms"]) for m in pending + signal_rows)
        backfill = signal_rows and now >= getattr(self, "_next_signal_backfill", 0)
        page_limit = 500 if backfill else 80
        since_u = max(0, oldest_ms // 1000 - 120)
        code, items, _ = self._http(
            f"{self.gateway_url}/api/media-archive/items?since={since_u}&limit={page_limit}",
            token=tok,
            method="GET",
            timeout_sec=6.0,
        )
        if code != 200 or not isinstance(items, list) or not items:
            return
        avail = [
            it for it in items
            if isinstance(it, dict)
            and it.get("state") == "available"
        ]
        if not avail:
            return
        if backfill:
            self._next_signal_backfill = now + 3600
        # Only exact IDs can associate an unmarked caption with a photo.
        signal_images = {
            it["msg_id"]: it for it in avail
            if str(it.get("msg_id") or "").startswith("sg_")
            and str(it.get("mime") or "").lower().startswith("image/")
            and "x-relay-kind=" not in str(it["mime"]).lower()
        }
        queued = {m["id"] for m in pending}
        pending.extend(
            dict(row, voice=False, video=False)
            for row in signal_rows
            if row["id"] not in queued and self._signal_archive_id(row["remote_msg_id"]) in signal_images
        )
        avail = [it for it in avail if not str(it.get("msg_id") or "").startswith("sg_")
                 or not str(it.get("mime") or "").lower().startswith("image/")]
        fetched = 0
        used_arc_ids: set[str] = set()
        for m in pending:
            if fetched >= 10:
                break
            mid = int(m["id"])
            m_ts = int(m["timestamp_ms"]) // 1000
            body_raw = str(m.get("body") or "").strip()
            bl = body_raw.lower()
            want_doc = any(tok_d in bl for tok_d in ("[document]", "[file]", "📄", "📎"))
            keys = {str(m.get("conversation_key") or "").lower(), str(m.get("sender") or "").lower()}
            for ident in m.get("identities") or []:
                for k in ("external_key", "conversation_key", "phone_or_handle"):
                    v = str(ident.get(k) or "").strip().lower()
                    if v:
                        keys.add(v)
            matched = signal_images.get(self._signal_archive_id(m["remote_msg_id"])) if m["channel"] == "SG" else None
            best_dt = 90
            for it in (() if matched else avail):
                aid = str(it.get("msg_id") or "")
                if aid in used_arc_ids:
                    continue
                it_mime = str(it.get("mime") or "").lower()
                is_img = it_mime.startswith("image/")
                if is_img and m["channel"] == "SG":
                    continue
                if m["video"] != it_mime.startswith("video/"):
                    continue
                if m["video"]:
                    if aid == m.get("remote_msg_id"):
                        matched = it
                        break
                elif m["voice"]:
                    if not it_mime.startswith("audio/"):
                        continue
                    if aid == m.get("remote_msg_id"):
                        matched = it
                        break
                elif it_mime.startswith("audio/") or want_doc == is_img:
                    continue
                it_ts = int(it.get("ts_unix") or 0)
                dt = abs(it_ts - m_ts)
                if dt > best_dt:
                    continue
                cj = str(it.get("chat_jid") or "").strip().lower()
                jid_match = cj in keys or any(cj and (cj in k or k in cj) for k in keys if len(k) >= 4)
                # WhatsApp LID JIDs (`@lid`) may not match `@s.whatsapp.net` keys; allow exact-second match (dt <= 3s)
                lid_ts_match = (not jid_match) and cj.endswith("@lid") and str(m.get("channel") or "").upper() == "WA" and dt <= 3
                if m["voice"] and (dt > 2 or not cj or cj not in keys):
                    continue
                if jid_match or lid_ts_match:
                    matched = it
                    best_dt = dt
            if not matched:
                continue
            used_arc_ids.add(str(matched["msg_id"]))
            arc_id = urllib.parse.quote(str(matched["msg_id"]), safe="")
            raw = self._http_bytes(f"{self.gateway_url}/api/media-archive/items/{arc_id}/bytes", tok, timeout_sec=12.0)
            if not raw:
                continue
            mime_l = str(matched.get("mime") or "").lower()
            if m["voice"]:
                self._save_voice(mid, raw)
                fetched += 1
            elif m["video"]:
                self._save_video(mid, raw, mime_l)
                fetched += 1
            elif mime_l.startswith("image/"):
                if _PILImage is None:
                    continue
                enc = _image_preview(raw)
                if not enc:
                    continue
                blob, rw, rh = enc
                out_p = media_dir / f"msg_{mid}.rgba"
                out_p.write_bytes(blob)
                ext = ".png" if "png" in mime_l else (".webp" if "webp" in mime_l else ".jpg")
                try:
                    (media_dir / f"msg_{mid}.orig{ext}").write_bytes(raw)
                except Exception:
                    pass
                self.store.set_message_media(mid, str(out_p), rw, rh)
                fetched += 1
            else:
                # Document / file attachment: save directly with a clean human-readable filename
                clean_name = body_raw.partition("\n")[0].strip()
                for pfx in ("[Document]", "[File]", "📄", "📎"):
                    if clean_name.startswith(pfx):
                        clean_name = clean_name[len(pfx):].strip()
                if not clean_name:
                    clean_name = str(matched.get("filename") or "").strip()
                safe = "".join(ch if (ch.isalnum() or ch in " ._-()") else "_" for ch in clean_name).strip()[:96]
                if not safe:
                    ext_guess = mimetypes.guess_extension(mime_l) or ".bin"
                    safe = f"document_{mid}{ext_guess}"
                elif "." not in safe:
                    ext_guess = mimetypes.guess_extension(mime_l) or ""
                    safe = f"{safe}{ext_guess}"
                out_p = media_dir / f"doc_{mid}_{safe}"
                out_p.write_bytes(raw)
                self.store.set_message_media(mid, str(out_p), 0, 0)
                fetched += 1

    def _notify_new_favorites(self, after_msg_id: int, token: str = "") -> None:
        """Emit desktop notifications via notify-send ONLY for pinned/favorite contacts."""
        if not shutil.which("notify-send"):
            return
        try:
            deadline = time.monotonic() + 2.0
            items = self.store.list_new_favorite_incoming(after_msg_id)
            for m in items:
                title = str(m.get("display_name") or m.get("sender") or "Relay").strip()
                ch = str(m.get("channel") or "").strip().upper()
                body = notification_preview(str(m.get("body") or ""))
                if not body:
                    continue
                summary = f"{title} ({ch})" if ch else title
                args = ["notify-send", "-a", "Relay", "-u", "normal"]
                avatar = _notification_icon(m.get("avatar_path") or "")
                cid = int(m["contact_id"])
                remaining = deadline - time.monotonic()
                retry = getattr(self, "_avatar_miss_until", {}).get(cid, 0)
                if not avatar and token and remaining > 0 and retry <= time.time() and _PILImage:
                    try:
                        path = self._fetch_avatar(cid, ch, m["conversation_key"], title,
                                                  token, min(0.6, remaining))
                        if path:
                            avatar = _notification_icon(str(path))
                    except OSError:
                        pass
                key = _photo_key(m)
                photo = None
                remaining = deadline - time.monotonic()
                if key and token and remaining > 0 and _PILImage is not None:
                    photo = self._http_bytes(
                        f"{self.gateway_url}/api/media-archive/items/{key}/bytes",
                        token, timeout_sec=remaining, limit=5 * 1024 * 1024,
                    )
                icon = _toast_image(default_data_dir() / "toasts", title, avatar, photo)
                if icon:
                    args.extend(["-i", str(icon), "-h", f"string:image-path:{icon}"])
                threading.Thread(
                    target=self._wait_for_notification,
                    args=([*args, "--action=default=Open", "--", summary, body],
                          int(m["contact_id"]), int(m["id"])), daemon=True,
                ).start()
        except Exception:
            pass

    def _wait_for_notification(self, args, cid: int, mid: int) -> None:
        try:
            result = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                    timeout=3600, text=True)
            if result.returncode or result.stdout.strip() != "default":
                return
            with self._notification_lock:
                self._notification_target = (cid, mid, time.monotonic())
            self._raise_relay()
        except (OSError, subprocess.TimeoutExpired):
            return

    def take_notification(self):
        with self._notification_lock:
            target, self._notification_target = self._notification_target, None
        if target and time.monotonic() - target[2] < 60:
            return target[:2]
        return None

    def _raise_relay(self) -> None:
        if shutil.which("hyprctl"):
            try:
                clients = json.loads(subprocess.check_output(["hyprctl", "clients", "-j"], timeout=2))
                for client in clients:
                    if client.get("class") in ("relay", "relay-shell", ".relay-shell-unwrapped"):
                        address = client.get("address", "")
                        if not re.fullmatch(r"0x[0-9a-fA-F]+", address):
                            continue
                        action = f'hl.dsp.focus({{window = hl.get_window("address:{address}")}})'
                        subprocess.run(["hyprctl", "dispatch", action], timeout=2, check=True)
                        return
            except (OSError, ValueError, subprocess.SubprocessError):
                pass
        with self._notification_lock:
            if time.monotonic() - self._last_launch < 5:
                return
            exe = Path.home() / ".nix-profile/bin/relay"
            command = [str(exe) if exe.is_file() else "relay"]
            if shutil.which("systemd-run"):
                command = ["systemd-run", "--user", "--collect", "--quiet", *command]
            subprocess.Popen(command, start_new_session=True)
            self._last_launch = time.monotonic()

    def send_voice(self, cid, channel, path, duration_ms, caption):
        if channel not in ("WA", "TG", "SG"):
            return {"ok": False, "error": "Choose Telegram, Signal or WhatsApp"}
        # Telegram captions are limited to 1024 characters. Allow for UTF-16 surrogates.
        separate = channel == "WA" or (channel == "TG" and len(caption.encode("utf-16-le")) > 2048)
        if separate and len(caption.encode("utf-16-le")) > 8192:
            return {"ok": False, "error": "Shorten the transcript to 4096 characters"}
        result = self.send_media(contact_id=cid, channel=channel, file_path=str(path),
                                 caption="" if separate else caption, voice_seconds=(duration_ms + 999) // 1000)
        if result.get("ok") and separate and caption:
            # Once audio is acknowledged, never offer an audio retry for a text failure.
            try:
                sent = self.send_message(contact_id=cid, channel=channel, text=caption,
                                         to_target=result["target"])
            except Exception:
                sent = {}
            if not sent.get("ok"):
                result.update(keep_text=True, error="Voice sent. Check text delivery before retrying.")
        return result

    def send_media(
        self,
        *,
        contact_id: int,
        channel: str,
        file_path: str,
        caption: str = "",
        voice_seconds: int = 0,
        client_message_id: str = "",
    ) -> dict[str, Any]:
        p = Path(file_path)
        if not p.is_file() or p.stat().st_size <= 0:
            return {"ok": False, "error": "Selected file is missing or empty"}
        if p.stat().st_size > 15 * 1024 * 1024:
            return {"ok": False, "error": "File exceeds 15 MB limit"}
        ch = normalize_channel(channel)
        tok = self.token
        if not tok:
            return {"ok": False, "error": "Relay gateway token not configured"}
        id_entry = self.store.recipient(contact_id, ch) if contact_id else {}
        contact = id_entry
        chat_jid = str(id_entry.get("external_key") or id_entry.get("conversation_key")) if id_entry else ""
        phone_or_handle = str(id_entry.get("phone_or_handle") or "") if id_entry else ""
        raw_title = str(contact["display_name"]) if contact else ""
        if voice_seconds and not (id_entry and (chat_jid or phone_or_handle)):
            return {"ok": False, "error": "No matching recipient for this channel"}
        mime = mimetypes.guess_type(p.name)[0] or "application/octet-stream"
        raw_bytes = p.read_bytes()
        code, data, err = self._http(
            f"{self.gateway_url}/api/relay/send_media",
            token=tok,
            method="POST",
            payload={
                **({"client_message_id": client_message_id} if client_message_id else {}),
                "channel": ch,
                "chat_jid": chat_jid,
                "phone_or_handle": phone_or_handle,
                "raw_title": raw_title,
                "filename": p.name,
                "mime": mime,
                "caption": caption.strip(),
                "voice_seconds": voice_seconds,
                "data_b64": base64.b64encode(raw_bytes).decode("ascii"),
            },
            timeout_sec=75.0,
        )
        if code != 200 or not isinstance(data, dict) or not data.get("ok"):
            return {"ok": False, "offline": code == 0 and err.startswith(("curl: (5)", "curl: (6)", "curl: (7)")),
                    "unconfirmed": code not in (400,401,403,413,422), "error": err or f"Gateway {ch} send_media failed"}
        summary = caption.strip() or ("🎤 Voice message" if voice_seconds else f"📷 {p.name}" if mime.startswith("image/") else f"🎥 {p.name}" if mime.startswith("video/") else f"📄 {p.name}")
        rec = self.store.record_local_outgoing(
            client_message_id=client_message_id,
            contact_id=contact_id if contact_id > 0 else None,
            channel=ch,
            to_target=str(data.get("chat_jid") or chat_jid or raw_title),
            chat_name=raw_title,
            body=summary,
            delivery_status="sent",
            remote_msg_id=f"{ch.lower()}:out:{data.get('msg_id', '')}",
        )
        if voice_seconds:
            media_dir = default_data_dir() / "media"
            media_dir.mkdir(parents=True, exist_ok=True)
            if not client_message_id:
                self._save_voice(rec["message_row_id"], raw_bytes)
            return {"ok": True, "message_row_id": rec["message_row_id"],
                    "target": str(data.get("chat_jid") or chat_jid)}
        # The gateway has already acknowledged delivery. A local cache failure
        # must never turn this into a failed send with a retry prompt.
        try:
            if mime.startswith("video/"):
                self._save_video(rec["message_row_id"], raw_bytes, mime)
            elif mime.startswith("image/"):
                enc = _image_preview(raw_bytes)
                if enc:
                    blob, rw, rh = enc
                    media_dir = default_data_dir() / "media"
                    media_dir.mkdir(parents=True, exist_ok=True)
                    out_p = media_dir / f"msg_{rec['message_row_id']}.rgba"
                    out_p.write_bytes(blob)
                    ext = ".png" if "png" in mime else ".webp" if "webp" in mime else ".jpg"
                    out_p.with_suffix(".orig" + ext).write_bytes(raw_bytes)
                    self.store.set_message_media(rec["message_row_id"], str(out_p), rw, rh)
        except OSError:
            pass
        return {"ok": True, "channel": ch, "contact_id": rec["contact_id"], "message_row_id": rec["message_row_id"]}

    def push_favorites(self, contact_ids: list[int], pinned: bool) -> None:
        tok = self.token
        if not tok or not contact_ids:
            return
        descs = self.store.favorite_descriptors(contact_ids)
        peer_base = getattr(self, "_last_peer_base", "")
        for d in descs:
            payload = {
                "fav_key": d["fav_key"],
                "channel": d["channel"],
                "display_name": d["display_name"],
                "phone_digits": d["phone_digits"],
                "pinned": bool(pinned),
            }
            self._http(
                f"{self.gateway_url}/api/relay/favorites",
                token=tok,
                method="POST",
                payload=payload,
                timeout_sec=4.0,
            )
            if peer_base:
                self._http(
                    f"{peer_base}/relay/peer/favorites",
                    token=tok,
                    method="POST",
                    payload=payload,
                    timeout_sec=4.0,
                )

    def edit_message(self, message_id: int, original: str, text: str) -> dict[str, Any]:
        row = self.store.reaction_target(message_id)
        text = text.strip()
        if not row or not can_edit_message(row) or not text or original != row["body"] or text == original.strip():
            return {"ok": False, "error": "Message changed or cannot be edited"}
        if not self.token:
            return {"ok": False, "error": "Gateway not configured"}
        status, result, error = self._http(
            f"{self.gateway_url}/api/relay/edit", token=self.token, method="POST",
            payload={"channel": row["channel"], "chat_jid": row["conversation_key"],
                     "target_ts_ms": row["timestamp_ms"], "target_msg_id": row["remote_msg_id"],
                     "original": original, "text": text}, timeout_sec=22.0,
        )
        if status != 200 or not isinstance(result, dict) or not result.get("ok"):
            return {"ok": False, "error": error or "Edit unconfirmed. Sync and check before retrying."}
        self.store.record_confirmed_edit(message_id, original, text, int(result["ts"]) * 1000)
        return {"ok": True}

    def send_reaction(self, *, message_id: int, emoji: str, remove: bool = False) -> dict[str, Any]:
        msg_row = self.store.reaction_target(message_id)
        if not msg_row or not emoji.strip():
            return {"ok": False, "error": "Missing message or reaction"}
        ch = msg_row["channel"]
        if ch == "TG" and not remove and emoji.strip().rstrip("\ufe0f") in ("😂", "😮"):
            return {"ok": False, "error": "Telegram doesn’t support this reaction. Choose another emoji."}
        if ch in ("SG", "TG"):
            if not self.token:
                return {"ok": False, "error": "Gateway not configured"}
            status, result, error = self._http(
                f"{self.gateway_url}/api/relay/react", token=self.token, method="POST",
                payload={
                    "channel": ch,
                    "chat_jid": msg_row["conversation_key"],
                    "target_ts_ms": msg_row["timestamp_ms"],
                    "target_msg_id": msg_row["remote_msg_id"] or "",
                    "target_from_me": bool(msg_row["is_outgoing"]),
                    "emoji": emoji,
                    "remove": bool(remove),
                    "sender_hint": msg_row["sender"],
                    "body_hint": msg_row["body"].strip()[:120],
                }, timeout_sec=20.0,
            )
            if status != 200 or not isinstance(result, dict) or not result.get("ok", ch == "SG"):
                if status >= 500 or status == 0:
                    service = "Telegram" if ch == "TG" else "Signal"
                    error = f"{service} reaction unconfirmed. Check the message before retrying."
                return {"ok": False, "error": error or "Could not sync reaction"}
        self.store.record_local_reaction(message_id=message_id, emoji=emoji, remove=remove)
        return {"ok": True}
