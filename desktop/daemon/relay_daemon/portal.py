"""Non-blocking XDG Desktop Portal (`org.freedesktop.portal.FileChooser` -> Flea) helpers via `busctl`."""
from __future__ import annotations

import json
import os
import shutil
import subprocess
import time
import urllib.parse
from pathlib import Path
from typing import Optional


def _portal_choose_file(
    method: str,
    title: str,
    *,
    current_name: str = "",
    timeout_sec: float = 300.0,
) -> Optional[str]:
    """Invoke `org.freedesktop.portal.FileChooser.{OpenFile,SaveFile}` (Flea) via `busctl --user`."""
    busctl = shutil.which("busctl") or "/run/current-system/sw/bin/busctl"
    if not Path(busctl).exists():
        return None

    env = dict(os.environ)
    if not env.get("DBUS_SESSION_BUS_ADDRESS"):
        uid = os.getuid()
        bus_path = f"/run/user/{uid}/bus"
        if Path(bus_path).exists():
            env["DBUS_SESSION_BUS_ADDRESS"] = f"unix:path={bus_path}"

    token = f"relay_{os.getpid()}_{int(time.time() * 1000) % 100000000}"

    # Start monitoring Request.Response signals BEFORE invoking the portal method so we never miss a fast reply.
    mon = subprocess.Popen(
        [
            busctl,
            "--user",
            "monitor",
            "--json=short",
            "--match",
            "type='signal',interface='org.freedesktop.portal.Request',member='Response'",
        ],
        stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL,
        text=True,
        env=env,
    )
    try:
        call_cmd = [
            busctl,
            "--user",
            "call",
            "org.freedesktop.portal.Desktop",
            "/org/freedesktop/portal/desktop",
            "org.freedesktop.portal.FileChooser",
            method,
            "ssa{sv}",
            "",
            title,
        ]
        if method == "SaveFile" and current_name:
            call_cmd += ["2", "handle_token", "s", token, "current_name", "s", current_name]
        else:
            call_cmd += ["1", "handle_token", "s", token]

        res = subprocess.run(call_cmd, capture_output=True, text=True, timeout=15.0, env=env)
        if res.returncode != 0:
            return None
        # Output format: o "/org/freedesktop/portal/desktop/request/1_xxx/relay_..."
        req_path = ""
        out_s = (res.stdout or "").strip()
        if '"' in out_s:
            parts = out_s.split('"')
            if len(parts) >= 2:
                req_path = parts[1]

        deadline = time.monotonic() + timeout_sec
        assert mon.stdout is not None
        while time.monotonic() < deadline:
            line = mon.stdout.readline()
            if not line:
                break
            line = line.strip()
            if not line.startswith("{"):
                continue
            try:
                ev = json.loads(line)
            except Exception:
                continue
            ev_path = str(ev.get("path") or "")
            if req_path and ev_path != req_path:
                continue
            if not req_path and token not in ev_path:
                continue
            payload = ev.get("payload") or {}
            data = payload.get("data") or []
            if len(data) < 2:
                return None
            response_code = int(data[0])
            if response_code != 0:
                return None
            results = data[1] if isinstance(data[1], dict) else {}
            uris_entry = results.get("uris")
            uris = []
            if isinstance(uris_entry, dict) and isinstance(uris_entry.get("data"), list):
                uris = uris_entry["data"]
            elif isinstance(uris_entry, list):
                uris = uris_entry
            if not uris:
                return None
            uri = str(uris[0])
            if uri.startswith("file://"):
                return urllib.parse.unquote(uri[7:])
            return uri
        return None
    finally:
        try:
            mon.terminate()
            mon.wait(timeout=1.5)
        except Exception:
            try:
                mon.kill()
            except Exception:
                pass


def portal_open_file(title: str = "Send photo or file via Relay") -> Optional[str]:
    return _portal_choose_file("OpenFile", title)


def portal_save_file(src_path: str, default_name: str = "relay_file", title: str = "Save Relay File") -> Optional[str]:
    src = Path(src_path)
    if not src.is_file():
        return None
    dest_str = _portal_choose_file("SaveFile", title, current_name=default_name)
    if not dest_str:
        return None
    dest = Path(dest_str)
    dest.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(src, dest)
    if shutil.which("notify-send"):
        try:
            subprocess.Popen(
                ["notify-send", "-a", "Relay", "Saved", dest.name],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
        except Exception:
            pass
    return str(dest)
