"""One local player and user-requested, session-only Orb transcripts."""
from concurrent.futures import ThreadPoolExecutor
import io
import math
import secrets
import socket
import tempfile
import json
import os
from pathlib import Path
import subprocess
import threading
import time
import urllib.parse
import urllib.request
import wave


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def transcribe(path: Path) -> str:
    root = Path(os.getenv("ORB_STATE_DIR") or Path.home() / ".orb")
    config = json.loads((root / "connection.json").read_text())
    base = next(config[k].strip().rstrip("/") for k in ("api_url", "apiUrl", "endpoint")
                if isinstance(config.get(k), str) and config[k].strip())
    url = urllib.parse.urlsplit(base)
    if not url.hostname or url.username is not None or url.query or url.fragment or not (
        url.scheme == "https" or (url.scheme == "http" and url.hostname in ("localhost", "127.0.0.1", "::1"))
    ):
        raise ValueError("Invalid Orb endpoint")
    lang = os.getenv("RELAY_VOICE_LANGUAGE", "fr")
    query = urllib.parse.urlencode(dict(language=lang, provider="auto", archive=0))
    endpoint = f"{base}/api/voice/transcribe?{query}"
    opener = urllib.request.build_opener(NoRedirect())
    # Orb requires a finalized WAV header and limits requests to 4 MiB.
    pcm = subprocess.run(
        ["ffmpeg", "-nostdin", "-v", "error", "-protocol_whitelist", "file,pipe",
         "-i", str(path), "-t", "601", "-vn", "-ar", "16000", "-ac", "1", "-f", "s16le", "-"],
        check=True, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=40,
    ).stdout
    if len(pcm) > 600 * 32000:
        raise OverflowError("Note exceeds ten minutes")
    parts = []
    chunk = 120 * 32000
    for start in range(0, len(pcm), chunk):
        audio = io.BytesIO()
        with wave.open(audio, "wb") as wav:
            wav.setparams((1, 2, 16000, 0, "NONE", "NONE"))
            wav.writeframes(pcm[start:start + chunk])
        req = urllib.request.Request(endpoint, data=audio.getvalue(), headers={
            "Content-Type": "audio/wav", "Authorization": "Bearer " + config["token"],
        })
        with opener.open(req, timeout=90) as response:
            parts.append(json.load(response)["text"].strip())
    return " ".join(parts).strip()


def waveform(path):
    """Decode locally at low resolution, keeping only 96 normalized peak levels."""
    rate = 4000
    limit = 1800
    pcm = subprocess.run(
        ["ffmpeg", "-nostdin", "-v", "error", "-protocol_whitelist", "file,pipe",
         "-i", str(path), "-t", str(limit + 1), "-vn", "-ar", str(rate), "-ac", "1",
         "-f", "s16le", "-"], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
        timeout=30, check=True,
    ).stdout
    samples = memoryview(pcm).cast("h")
    n = len(samples)
    if not n or n > limit * rate:
        return 0, []
    return n * 1000 // rate, sample_peaks(samples)


def sample_peaks(samples):
    n = len(samples)
    peaks = []
    for i in range(96):
        block = samples[i*n//96 : (i+1)*n//96]
        peaks.append(max(abs(min(block, default=0)), max(block, default=0)))
    peak = max(1, max(peaks))
    return [round(100 * math.sqrt(x / peak)) for x in peaks]


class VoiceNotes:
    def __init__(self):
        self.lock = threading.RLock()
        self.player = None
        self.playing = None
        self.paused = False
        self.position = self.duration = 0
        self.ipc = None
        self.scanner = ThreadPoolExecutor(max_workers=1, thread_name_prefix="voice-peaks")
        self.waves = {}
        self.pending = set()
        self.transcripts = {}
        self.expanded = set()
        self.errors = {}

    def stop(self):
        with self.lock:
            self._close()
            self.scanner.shutdown(wait=False, cancel_futures=True)

    def _close(self):
        if self.ipc:
            self.ipc.close()
        if self.player and self.player.poll() is None:
            self.player.terminate()
        self.player = self.playing = self.ipc = None
        self.position = self.duration = 0
        self.paused = False

    def _command(self, *args):
        self.ipc.sendall((json.dumps({"command": args}) + "\n").encode())

    def _start(self, path, seek_ms):
        self._close()
        self.ipc, child = socket.socketpair()
        with child:
            fd = child.fileno()
            self.paused = seek_ms is not None
            self.position = seek_ms or 0
            self.player = subprocess.Popen(
                ["mpv", "--no-config", "--no-video", "--no-terminal", "--load-scripts=no",
                 "--load-unsafe-playlists=no", f"--input-ipc-client=fd://{fd}",
                 *(["--pause", f"--start={seek_ms / 1000}"] if self.paused else []),
                 "--", str(path)], pass_fds=(fd,), stdin=subprocess.DEVNULL,
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            )
        self.playing = path
        threading.Thread(target=self._observe, args=(self.ipc, self.player), daemon=True).start()
        self._command("observe_property", 1, "time-pos")
        self._command("observe_property", 2, "duration")

    def _observe(self, ipc, player):
        try:
            with ipc.makefile("rb") as stream:
                for line in stream:
                    event = json.loads(line)
                    with self.lock:
                        if ipc is not self.ipc:
                            return
                        value = event.get("data")
                        if event.get("event") == "property-change" and isinstance(value, (int, float)):
                            if event.get("name") == "time-pos" and not self.paused:
                                self.position = max(0, round(value * 1000))
                            elif event.get("name") == "duration":
                                self.duration = max(0, round(value * 1000))
        except (OSError, ValueError):
            pass
        finally:
            player.wait()

    def toggle(self, path: Path, transcript: bool, seek_ms=None):
        with self.lock:
            self.errors.pop(path, None)
            if transcript:
                if path in self.transcripts:
                    self.expanded.symmetric_difference_update({path})
                elif path not in self.pending:
                    self.pending.add(path)
                    threading.Thread(target=self._request, args=(path,), daemon=True).start()
                return
            try:
                if self.playing != path or self.player.poll() is not None:
                    self._start(path, seek_ms)
                elif seek_ms is not None:
                    self._command("seek", seek_ms / 1000, "absolute+exact")
                    self.position = seek_ms
                else:
                    self.paused = not self.paused
                    self._command("set_property", "pause", self.paused)
            except OSError:
                self._close()
                self.errors[path] = "Player unavailable"

    def _scan(self, path):
        try:
            result = waveform(path)
        except (OSError, ValueError, subprocess.SubprocessError):
            result = (0, [])
        with self.lock:
            self.waves[path] = result

    def _request(self, path):
        text = ""
        error = "No speech detected"
        try:
            text = transcribe(path)
        except FileNotFoundError:
            error = "Check your Orb connection and audio tools"
        except OverflowError:
            error = "Transcription supports up to 10 minutes"
        except Exception:
            error = "Could not transcribe. Check Orb and retry."
        with self.lock:
            self.pending.discard(path)
            if text:
                self.transcripts[path] = text
                self.expanded.add(path)
            else:
                self.errors[path] = error

    def decorate(self, messages):
        with self.lock:
            if self.player and self.player.poll() is not None:
                if self.player.returncode:
                    self.errors[self.playing] = "Playback failed"
                self._close()
            for msg in messages:
                path = Path(msg["media_path"])
                if not path.name.startswith("voice_"):
                    continue
                if path not in self.waves:
                    self.waves[path] = None
                    self.scanner.submit(self._scan, path)
                duration, peaks = self.waves[path] or (0, [])
                caption = msg.get("body", "")
                if (msg.get("is_outgoing") and caption and not caption.startswith(("🎤", "🎵", "[Voice]", "[Audio]"))
                        and path not in self.transcripts):
                    self.transcripts[path] = caption
                    self.expanded.add(path)
                active = self.playing == path
                msg.update(voice=True, playing=active and not self.paused, transcribing=path in self.pending,
                           position_ms=self.position if active else 0,
                           duration_ms=(self.duration if active else 0) or duration,
                           waveform=peaks, scanning=self.waves[path] is None,
                           transcript=self.transcripts.get(path, "") if path in self.expanded else "",
                           voice_error=self.errors.get(path, ""), cached=path in self.transcripts)


class VoiceRecorder:
    """One contact-bound draft. Only an explicit send can upload the audio to Relay."""

    def __init__(self, player):
        self.player = player
        self.lock = threading.RLock()
        self.process = self.directory = self.timer = None
        self.key = ""
        self.duration = 0
        self.last_lease = 0.0
        self.live_peaks = []
        self.live_blocks = 0

    def _live_status(self):
        # One bar per complete 40 ms of 16 kHz mono s16. Pin bins to sample
        # offsets, not UI polls, so delayed frames never stretch the signal.
        size = self.raw.stat().st_size
        block_bytes = 640 * 2
        blocks = size // block_bytes
        start = max(self.live_blocks, blocks - 192)
        if blocks > start:
            with self.raw.open("rb") as pcm:
                pcm.seek(start * block_bytes)
                samples = memoryview(pcm.read((blocks - start) * block_bytes)).cast("h")
            for i in range(0, len(samples), 640):
                block = samples[i:i+640]
                peak = max(-min(block), max(block))
                # Fixed scale keeps silence flat instead of amplifying room noise.
                self.live_peaks.append(round(100 * math.sqrt(min(1, max(0, peak - 100) / 16000))))
            self.live_peaks = self.live_peaks[-192:]
            self.live_blocks = blocks
        return dict(ok=True, recording=True, duration_ms=size // 32, waveform=self.live_peaks.copy())

    def _stop_capture(self):
        if self.process is not None:
            if self.process.poll() is None:
                self.process.terminate()
                try:
                    self.process.wait(timeout=2)
                except subprocess.TimeoutExpired:
                    self.process.kill()
                    self.process.wait()
            self.process = None

    def _stop_preview(self):
        with self.player.lock:
            if self.player.playing == self.note:
                self.player._close()
            self.player.errors.pop(self.note, None)

    def close(self):
        with self.lock:
            self._stop_capture()
            if self.timer:
                self.timer.cancel()
                self.timer = None
            if self.directory:
                self._stop_preview()
                self.directory.cleanup()
                self.directory = None
            self.key = ""
            self.duration = 0
            self.live_blocks = 0
            self.live_peaks = []

    def _lease(self):
        # A crashed window must not leave the microphone running.
        if self.timer:
            self.timer.cancel()

        def expire():
            with self.lock:
                if self.timer is timer:
                    self.close()

        self.last_lease = time.monotonic()
        timer = threading.Timer(6 if self.process else 3600, expire)
        self.timer = timer
        timer.daemon = True
        timer.start()

    def _start(self, cid):
        if self.key or cid <= 0:
            return dict(ok=False, error="Finish the current voice note first")
        self.directory = tempfile.TemporaryDirectory(prefix="relay-note-")
        self.note = Path(self.directory.name) / "voice-note.ogg"
        self.raw = self.note.with_suffix(".pcm")
        self.cid = cid
        self.key = secrets.token_hex(16)
        with self.player.lock:
            self.player._close()
        try:
            with self.raw.open("wb") as out:
                self.process = subprocess.Popen(
                    ["stdbuf", "-o0", "pw-record", "--raw", "--latency=40ms", "--rate=16000", "--channels=1", "--format=s16",
                     "--sample-count=9600000", "-"],
                    stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.DEVNULL)
        except OSError:
            self.close()
            return dict(ok=False, error="Microphone unavailable")
        self._lease()
        return dict(ok=True, key=self.key, recording=True)

    def _finish(self):
        self._stop_capture()
        self.duration = min(600000, self.raw.stat().st_size // 32)
        if self.duration < 250:
            self.close()
            return dict(ok=False, error="No audio captured. Check the microphone.")
        try:
            subprocess.run(
                ["ffmpeg", "-nostdin", "-v", "error", "-f", "s16le", "-ar", "16000", "-ac", "1",
                 "-i", str(self.raw), "-t", "600", "-c:a", "libopus", "-application", "voip",
                 "-b:a", "32k", str(self.note)],
                check=True, stderr=subprocess.DEVNULL, timeout=30)
        except (OSError, subprocess.SubprocessError):
            self.close()
            return dict(ok=False, error="Could not encode voice note")
        # The temporary PCM is already available, so preview needs no second decode.
        peaks = sample_peaks(memoryview(self.raw.read_bytes()).cast("h"))
        self.raw.unlink(missing_ok=True)
        self._lease()
        return dict(ok=True, duration_ms=self.duration, waveform=peaks)

    def handle(self, req, engine):
        action = req.get("action")
        cid = int(req["contact_id"])
        with self.lock:
            if action == "record":
                return self._start(cid)
            if not self.key or req.get("key") != self.key or cid != self.cid:
                return dict(ok=False, expired=True, error="Voice draft expired")
            if action == "discard":
                self.close()
                return dict(ok=True)
            if self.process:
                if action == "stop" or self.process.poll() is not None:
                    return self._finish()
                if time.monotonic() - self.last_lease >= 1:
                    self._lease()
                return self._live_status()
            self._lease()
            if action in ("preview", "seek"):
                seek = max(0, min(self.duration - 1, int(req["position_ms"]))) if action == "seek" else None
                self.player.toggle(self.note, False, seek)
            if action in ("preview", "status", "seek"):
                with self.player.lock:
                    active = self.player.playing == self.note and self.player.player.poll() is None
                    return dict(ok=True, duration_ms=self.duration, playing=active and not self.player.paused,
                                position_ms=self.player.position if active else 0,
                                error=self.player.errors.get(self.note, ""))
            if action == "transcribe":
                self._stop_preview()
                try:
                    text = transcribe(self.note)
                except Exception:
                    return dict(ok=False, error="Transcription failed. Retry or send audio only.")
                return dict(ok=bool(text), text=text, error="" if text else "No speech detected")
            if action == "send":
                self._stop_preview()
                result = engine.send_voice(self.cid, req.get("channel"), self.note,
                                           self.duration, str(req.get("caption", "")).strip())
                if result.get("ok"):
                    self.close()
                return result
            return dict(ok=False, error="Unknown voice action")
