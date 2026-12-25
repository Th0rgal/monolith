"""Relay must start Wayland while the first local snapshot is still pending."""
import json
import os
from pathlib import Path
import select
import socket
import subprocess
import sys
import tempfile


def listen(path):
    server = socket.socket(socket.AF_UNIX)
    server.bind(str(path))
    server.listen()
    server.settimeout(10)
    return server


def request(conn):
    conn.settimeout(5)
    with conn.makefile("rb") as stream:
        return json.loads(stream.readline())


def check_startup(binary):
    with tempfile.TemporaryDirectory() as tmp:
        rpc = Path(tmp) / "relay.sock"
        display = Path(tmp) / "wayland"
        env = dict(os.environ, RELAY_SOCKET_PATH=str(rpc), RELAY_THEME="dark",
                   WAYLAND_DISPLAY=str(display))
        env.pop("WAYLAND_SOCKET", None)
        with listen(rpc) as daemon, listen(display) as compositor, subprocess.Popen(
            [binary], env=env
        ) as child:
            try:
                with daemon.accept()[0] as ping:
                    assert request(ping)["op"] == "ping"
                    ping.sendall(b'{"ok":true,"service":"relay-locald"}\n')
                with daemon.accept()[0] as inbox:
                    req = request(inbox)
                    assert req["op"] == "snapshot", req["op"]
                    assert req["active_contact_id"] == 0 and not req.get("visible_ids")
                    # Waiting for the RPC to time out before opening Wayland also fails.
                    ready, _, _ = select.select([compositor, inbox], [], [], 5)
                    assert compositor in ready and inbox not in ready, "blocked on inbox"
            finally:
                child.kill()


if __name__ == "__main__":
    check_startup(sys.argv[1])
