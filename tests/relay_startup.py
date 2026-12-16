"""Check the first Relay RPCs without a graphical session or a live inbox.

Run with python3 tests/relay_startup.py ./result/bin/relay
"""
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile


def check_startup(binary: str) -> None:
    with tempfile.TemporaryDirectory() as tmp, socket.socket(socket.AF_UNIX) as server:
        path = str(Path(tmp) / "relay.sock")
        server.bind(path)
        server.listen()
        server.settimeout(5)
        env = dict(os.environ, RELAY_SOCKET_PATH=path, RELAY_THEME="dark")
        with subprocess.Popen([binary], env=env) as child:
            try:
                for expected in ("ping", "snapshot"):
                    conn, _ = server.accept()
                    with conn:
                        conn.settimeout(5)
                        with conn.makefile("rb") as stream:
                            request = json.loads(stream.readline())
                        if request.get("op") != expected:
                            raise AssertionError(f"expected {expected}, got {request.get('op')}")
                        if expected == "ping":
                            conn.sendall(b'{"ok":true,"service":"relay-locald"}\n')
                        else:
                            # Stop before handing off to Wayland. A sync here blocks
                            # the first frame on every remote bridge.
                            return
            finally:
                if child.poll() is None:
                    child.kill()


if __name__ == "__main__":
    check_startup(sys.argv[1])
