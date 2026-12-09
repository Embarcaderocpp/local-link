"""End-to-end check of the shipped JAR over loopback. No external service or browser is opened."""
import os
from pathlib import Path
import re
import socket
import subprocess
import sys
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "dist" / "locallink.jar"
JAVA = str(Path(os.environ["JAVA_HOME"], "bin", "java")) if os.environ.get("JAVA_HOME") else "java"
JAVAC = str(Path(os.environ["JAVA_HOME"], "bin", "javac")) if os.environ.get("JAVA_HOME") else "javac"
ID = re.compile(r"[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
LINUX = sys.platform.startswith("linux")


class Device:
    def __init__(self, base, name, env):
        self.base = base
        self.name = name
        self.profile = base / name
        self.env = env
        self.process = None
        self.log = None
        self.port = 0

    def argv(self, *args):
        return [JAVA, "-XX:-UsePerfData", "-Djava.awt.headless=true", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-jar", str(JAR),
                "--profile", str(self.profile), *args]

    def cli(self, *args, data=b"", expect=0):
        proc = subprocess.run(self.argv(*args), input=data, capture_output=True, env=self.env, timeout=32)
        assert proc.returncode == expect, (args, proc.returncode, proc.stdout.decode(), proc.stderr.decode())
        return proc.stdout

    def start(self):
        args = ["serve", "--bind", "127.0.0.1", "--port", str(self.port), "--name", self.name]
        if not LINUX:
            args.append("--no-open")
        logfile = self.base / (self.name + ".log")
        self.log = logfile.open("ab")
        self.process = subprocess.Popen(self.argv(*args), stdout=self.log, stderr=self.log, env=self.env)
        deadline = time.monotonic() + 15
        while True:
            if self.process.poll() is not None or time.monotonic() >= deadline:
                raise RuntimeError(logfile.read_text(encoding="utf-8", errors="replace"))
            if (self.profile / "control.properties").exists():
                ping = subprocess.run(self.argv("status"), capture_output=True, env=self.env, timeout=4)
                if ping.returncode == 0:
                    status = ping.stdout.decode()
                    break
            time.sleep(.04)
        self.port = int(re.search(r"Порт: (\d+)", status)[1])

    def stop(self):
        if self.process and self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(timeout=12)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait()
        if self.log:
            self.log.close()


def simulate_missing_ack(sender, message_id):
    # Model a crash after the remote commit and before the sender recorded the acknowledgement.
    meta = sender.profile / "events" / (message_id + ".properties")
    raw = meta.read_bytes()
    assert b"state=sent" in raw
    meta.write_bytes(raw.replace(b"state=sent", b"state=pending"))


def run(base):
    classes = base / "checks"
    classes.mkdir()
    subprocess.run([JAVAC, "--release", "21", "-encoding", "UTF-8", "-cp", str(JAR), "-d", str(classes),
                    str(ROOT / "tests" / "Checks.java")], check=True)
    checks = [JAVA, "-XX:-UsePerfData", "-Djava.awt.headless=true", "-cp", str(JAR) + os.pathsep + str(classes),
              "locallink.app.Checks"]
    subprocess.run(checks, check=True, timeout=30)
    env = os.environ.copy()
    opened = base / "browser.log"
    if LINUX:
        opener = base / "xdg-open"
        opener.write_text('#!/bin/sh\nprintf "%s\\n" "$1" >> "$LOCALLINK_TEST_OPENS"\n', encoding="utf-8")
        opener.chmod(0o700)
        env.update(PATH=str(base) + os.pathsep + env["PATH"], LOCALLINK_TEST_OPENS=str(opened), DISPLAY=":test")
    a, b = Device(base, "Первый", env), Device(base, "Второй", env)
    # Exercise code-only discovery when the default port is available; leave existing receivers alone.
    try:
        with socket.socket() as tcp, socket.socket(type=socket.SOCK_DGRAM) as udp:
            tcp.bind(("127.0.0.1",45873))
            udp.bind(("127.0.0.1",45873))
            a.port = 45873
    except OSError:
        pass
    try:
        a.start()
        b.start()
        a.cli("send", "без привязки", expect=1)
        offer = a.cli("invite").decode()
        code = re.search(r"Код: (\S+)", offer)[1]
        address = "127.0.0.1:" + str(a.port)
        b.cli("pair", "0000-0000-0000-0000", address, expect=1)
        b.cli("pair", code.lower(), *([] if a.port == 45873 else [address]))
        b.cli("pair", code, address, expect=1)
        assert "Второй" in a.cli("status").decode()
        assert "Первый" in b.cli("status").decode()
        print("PASS  Pairing, wrong and consumed invitation codes", flush=True)

        body = "# Привет 🌱\r\n\r\n- **важно**\r\n- https://example.org/путь\r\n\r\n```java\r\nint n = 2;\r\n```\r\n".encode()
        text_id = ID.search(a.cli("send", "--stdin", data=body).decode())[0]
        paths = []
        for device in [a, b]:
            assert device.cli("read", text_id) == body
            path = Path(device.cli("path", text_id).decode().strip())
            paths.append(path)
            assert path.suffix == ".md" and path.read_bytes() == body
        assert paths[0] != paths[1]
        assert not opened.exists()
        src = base / "обратный текст.md"
        src.write_bytes(b"## From a file\n\n1. one\n")
        reply = ID.search(b.cli("send", "--file", str(src)).decode())[0]
        assert a.cli("read", reply) == src.read_bytes()
        print("PASS  Exact Markdown bodies and files on both devices, both directions", flush=True)

        url = "https://example.org/test?q=1&lang=ru#top"
        link_id = ID.search(a.cli("send", url).decode())[0]
        assert b.cli("read", link_id).decode() == url
        assert link_id in b.cli("history", "links").decode()
        assert link_id not in b.cli("history", "text").decode()
        b.cli("open", link_id, data=b"n\n")
        if LINUX:
            assert opened.read_text().splitlines() == [url]
            b.cli("open", link_id, data=b"y\n")
            assert opened.read_text().splitlines() == [url, url]
        subprocess.run(checks + ["--live", str(a.profile), str(b.profile)], check=True, timeout=30)
        a.stop()
        b.stop()
        simulate_missing_ack(a, link_id)
        # Simulate DHCP: force delivery to discover the already pinned peer at its actual address.
        peer_path = a.profile / "peer.properties"
        peer_path.write_bytes(peer_path.read_bytes().replace(b"host=127.0.0.1", b"host=127.0.0.2"))
        a.start()
        b.start()
        a.cli("retry", link_id)
        assert b.cli("history", "links").decode().count(link_id) == 1
        if LINUX:
            assert opened.read_text().splitlines() == [url, url]
        print("PASS  Browser dispatch, consent, durable deduplication and address recovery", flush=True)

        b.stop()
        failed_id = ID.search(a.cli("send", "отложенное сообщение", expect=2).decode())[0]
        assert b"failed" in a.cli("history")
        b.start()
        a.cli("retry", failed_id)
        assert b.cli("read", failed_id).decode() == "отложенное сообщение"
        b.cli("settings", "--ttl", "1", "--auto-open", "off")
        b.cli("clear", data=b"y\n")
        assert not paths[1].exists() and paths[0].exists()
        a.stop()
        simulate_missing_ack(a, link_id)
        a.start()
        a.cli("retry", link_id)
        assert link_id not in b.cli("history").decode()
        b.cli("forget", data=b"y\n")
        a.cli("send", "после отвязки", expect=2)
        assert "не привязан" in b.cli("status").decode()
        print("PASS  Offline retry, local clear, receipt tombstones and revocation", flush=True)
    finally:
        a.stop()
        b.stop()


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="locallink-test-") as directory:
        run(Path(directory))
