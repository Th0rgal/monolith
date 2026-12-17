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
import os
import re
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

from .store import RelayDesktopStore, default_data_dir, normalize_channel, normalize_phone_digits

try:
    from PIL import Image as _PILImage
except Exception:
    _PILImage = None


def _encode_premul_rgba(
    raw_bytes: bytes,
    max_w: int,
    max_h: int,
    *,
    square_crop: bool = False,
) -> Optional[tuple[bytes, int, int]]:
    """Decode JPEG/PNG/WebP bytes into a 4-byte (u16 w, u16 h) + premultiplied RGBA8 blob."""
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
            scale = min(max_w / w, max_h / h, 1.0)
            nw = max(1, int(round(w * scale)))
            nh = max(1, int(round(h * scale)))
            if nw != w or nh != h:
                im = im.resize((nw, nh), _PILImage.Resampling.LANCZOS)
        rw, rh = im.size
        raw = bytearray(im.tobytes())
        # Premultiply RGB by A for LeanUI Prim.image
        for i in range(0, len(raw), 4):
            a = raw[i + 3]
            if a == 0:
                raw[i] = 0
                raw[i + 1] = 0
                raw[i + 2] = 0
            elif a < 255:
                raw[i] = (raw[i] * a + 127) // 255
                raw[i + 1] = (raw[i + 1] * a + 127) // 255
                raw[i + 2] = (raw[i + 2] * a + 127) // 255
        header = struct.pack("<HH", rw, rh)
        return header + bytes(raw), rw, rh
    except Exception:
        return None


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
            mask = _PILImage.new("L", (76, 76))
            ImageDraw.Draw(mask).ellipse((0, 0, 75, 75), fill=255)
            ImageDraw.Draw(image).ellipse((108, 108, 191, 191), fill="white")
            image.paste(badge.resize(mask.size), (112, 112), mask)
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
WATERMARK_OVERLAP_SEC = 30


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
        self._sync_lock = threading.Lock()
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

                # Desktop notifications ONLY for Favorites (skip initial cold backfill)
                if raw_since > 0 and inserted_count > 0 and prev_max_id > 0:
                    self._notify_new_favorites(prev_max_id, tok)

                # Background avatar & inline media thumbnail sync (non-fatal)
                self._sync_avatars(tok)
                self._sync_media_thumbnails(tok)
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

    def drain_pending_sms_outbox(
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

            # 1. Direct Mobile Peer (preferred: immediate SmsManager confirmation)
            if peer is not None and bool(peer.get("sms_ready", True)):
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

            # 2. KDE Connect LAN fallback
            if kde is not None:
                ok, _ = self._send_sms_via_kdeconnect(kde[0], to_phone, body)
                if ok:
                    self.store.update_sms_outbox_status(cid, status="sent", transport="kdeconnect")
                    drained += 1
                    continue

            # 3. Spark Gateway SMS outbox when gateway hasn't received it yet
            if tok and self.gateway_url and (gw_online or not job.get("remote_outbox_id")):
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
    ) -> dict[str, Any]:
        ch = normalize_channel(channel)
        clean_text = (text or "").strip()
        if not clean_text:
            return {"ok": False, "error": "Message text is required"}

        tok = self.token
        if ch in ("WA", "TG", "SG"):
            # Resolve contact metadata before sending via Spark bridge
            snap = self.store.get_snapshot(active_contact_id=contact_id) if contact_id > 0 else {"contacts": []}
            contact = next((c for c in snap["contacts"] if int(c["id"]) == contact_id), None)
            id_entry = (
                next((i for i in (contact.get("identities") or []) if i["channel"] == ch), None)
                if contact
                else None
            )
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
                    "channel": ch,
                    "chat_jid": chat_jid,
                    "phone_or_handle": phone_or_handle,
                    "raw_title": raw_title,
                    "text": clean_text,
                    "reply_to_sender": reply_to_sender.strip(),
                    "reply_to_text": reply_to_text.strip()[:240],
                    "reply_to_msg_id": reply_remote_id,
                },
                timeout_sec=18.0,
            )
            if code != 200 or not isinstance(data, dict) or not data.get("ok"):
                return {"ok": False, "error": err or f"Gateway {ch} send failed"}
            # Some bridges acknowledge a send without a message ID. Never
            # reuse the same UNIQUE remote ID for every such acknowledgement.
            gateway_id = str(data.get('msg_id') or '').strip()
            rem_id = f"{ch.lower()}:out:{gateway_id}" if gateway_id else ""
            rec = self.store.record_local_outgoing(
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

    def _sync_media_thumbnails(self, tok: str) -> None:
        if not tok or self._http is not curl_json:
            return
        pending = self.store.list_messages_needing_media(limit=30)
        if not pending:
            return
        oldest_ms = min(int(m["timestamp_ms"]) for m in pending)
        since_u = max(0, oldest_ms // 1000 - 120)
        code, items, _ = self._http(
            f"{self.gateway_url}/api/media-archive/items?since={since_u}&limit=80",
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
            and not str(it.get("mime") or "").startswith("video/")
        ]
        if not avail:
            return
        media_dir = default_data_dir() / "media"
        media_dir.mkdir(parents=True, exist_ok=True)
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
            matched = None
            best_dt = 90
            for it in avail:
                aid = str(it.get("msg_id") or "")
                if aid in used_arc_ids:
                    continue
                it_mime = str(it.get("mime") or "").lower()
                is_img = it_mime.startswith("image/")
                if want_doc and is_img:
                    continue
                if not want_doc and not is_img:
                    continue
                it_ts = int(it.get("ts_unix") or 0)
                dt = abs(it_ts - m_ts)
                if dt > best_dt:
                    continue
                cj = str(it.get("chat_jid") or "").strip().lower()
                jid_match = cj in keys or any(cj and (cj in k or k in cj) for k in keys if len(k) >= 4)
                # WhatsApp LID JIDs (`@lid`) may not match `@s.whatsapp.net` keys; allow exact-second match (dt <= 3s)
                lid_ts_match = (not jid_match) and cj.endswith("@lid") and str(m.get("channel") or "").upper() == "WA" and dt <= 3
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
            if mime_l.startswith("image/"):
                if _PILImage is None:
                    continue
                enc = _encode_premul_rgba(raw, 260, 180, square_crop=False)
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
                clean_name = body_raw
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
                raw = " ".join(str(m.get("body") or "").split())
                if not raw:
                    continue
                body = _PHOTO.sub("", raw) or "Photo"
                if _PHOTO.match(raw) and body.lower() in ("image", "sent a photo"):
                    body = "Photo"
                body = body[:180]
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
                subprocess.Popen(
                    [*args, "--", summary, body],
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                )
        except Exception:
            pass

    def send_media(
        self,
        *,
        contact_id: int,
        channel: str,
        file_path: str,
        caption: str = "",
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
        snap = self.store.get_snapshot(active_contact_id=contact_id) if contact_id > 0 else {"contacts": []}
        contact = next((c for c in snap["contacts"] if int(c["id"]) == contact_id), None)
        id_entry = next((i for i in (contact.get("identities") or []) if i["channel"] == ch), None) if contact else None
        chat_jid = str(id_entry.get("external_key") or id_entry.get("conversation_key")) if id_entry else ""
        phone_or_handle = str(id_entry.get("phone_or_handle") or "") if id_entry else ""
        raw_title = str(contact["display_name"]) if contact else ""
        mime = mimetypes.guess_type(p.name)[0] or "application/octet-stream"
        raw_bytes = p.read_bytes()
        code, data, err = self._http(
            f"{self.gateway_url}/api/relay/send_media",
            token=tok,
            method="POST",
            payload={
                "channel": ch,
                "chat_jid": chat_jid,
                "phone_or_handle": phone_or_handle,
                "raw_title": raw_title,
                "filename": p.name,
                "mime": mime,
                "caption": caption.strip(),
                "data_b64": base64.b64encode(raw_bytes).decode("ascii"),
            },
            timeout_sec=75.0,
        )
        if code != 200 or not isinstance(data, dict) or not data.get("ok"):
            return {"ok": False, "error": err or f"Gateway {ch} send_media failed"}
        summary = caption.strip() or (f"📷 {p.name}" if mime.startswith("image/") else f"📄 {p.name}")
        rec = self.store.record_local_outgoing(
            contact_id=contact_id if contact_id > 0 else None,
            channel=ch,
            to_target=str(data.get("chat_jid") or chat_jid or raw_title),
            chat_name=raw_title,
            body=summary,
            delivery_status="sent",
            remote_msg_id=f"{ch.lower()}:out:{data.get('msg_id', '')}",
        )
        if mime.startswith("image/"):
            enc = _encode_premul_rgba(raw_bytes, 260, 180, square_crop=False)
            if enc:
                blob, rw, rh = enc
                media_dir = default_data_dir() / "media"
                media_dir.mkdir(parents=True, exist_ok=True)
                out_p = media_dir / f"msg_{rec['message_row_id']}.rgba"
                out_p.write_bytes(blob)
                self.store.set_message_media(rec["message_row_id"], str(out_p), rw, rh)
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

    def send_reaction(self, *, message_id: int, emoji: str, remove: bool = False) -> dict[str, Any]:
        msg_row = self.store.record_local_reaction(message_id=message_id, emoji=emoji, remove=remove)
        if msg_row is None:
            return {"ok": False, "error": "Unknown message_id"}
        if str(msg_row.get("channel")) == "SG" and self.token:
            self._http(
                f"{self.gateway_url}/api/relay/react",
                token=self.token,
                method="POST",
                payload={
                    "channel": "SG",
                    "chat_jid": str(msg_row.get("conversation_key") or ""),
                    "target_ts_ms": int(msg_row.get("timestamp_ms") or 0),
                    "emoji": emoji,
                    "remove": bool(remove),
                    "sender_hint": str(msg_row.get("sender") or ""),
                    "body_hint": str(msg_row.get("body") or "")[:120],
                },
                timeout_sec=12.0,
            )
        return {"ok": True}
