"""APK + real desktop UI smoke test. Use a disposable running Android emulator.

Run from the repo root: python3 android/tests/emulator_smoke.py --reset-test-app
This explicitly clears LocalLink's data on the selected emulator, never on a physical device.
"""
import argparse
import os
from pathlib import Path
import re
import shlex
import subprocess
import tempfile
import sys
import time
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--reset-test-app", action="store_true", required=True)
parser.add_argument("--serial", default="emulator-5554")
args = parser.parse_args()
if not args.serial.startswith("emulator-"):
    raise SystemExit("Only a disposable Android emulator is supported.")
sdk = Path(os.environ.get("ANDROID_HOME", Path.home() / "Android/Sdk"))
ADB = [str(sdk / "platform-tools/adb"), "-s", args.serial]
JAVA = str(Path(os.environ["JAVA_HOME"], "bin/java")) if os.environ.get("JAVA_HOME") else "java"
APK = ROOT / "android/app/build/outputs/apk/debug/app-debug.apk"
APP = "locallink.android"
REPORT = ROOT / "android/build/emulator-check"
REPORT.mkdir(parents=True, exist_ok=True)


def adb(*parts):
    return subprocess.check_output([*ADB, *parts], timeout=20)


def shell(*parts):
    return adb("shell", shlex.join(parts)).decode()


def ui():
    for _ in range(3):
        data = adb("exec-out", "uiautomator", "dump", "/dev/tty")
        start = data.find(b"<?xml")
        if start >= 0 and b"</hierarchy>" in data:
            return ET.fromstring(data[start:data.index(b"</hierarchy>") + len(b"</hierarchy>")])
        time.sleep(.5)
    raise AssertionError("Android did not return a view hierarchy")


def wait_for(predicate, seconds=25):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        value = predicate()
        if value:
            return value
        time.sleep(.25)
    raise AssertionError("Timed out waiting for expected state")


def find(attr, value):
    return next((n for n in ui().iter("node") if n.get(attr) == value), None)


def click(attr, value):
    node = find(attr, value)
    assert node is not None, (attr, value)
    x, y, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
    shell("input", "tap", str((x + right) // 2), str((y + bottom) // 2))


def share(body):
    shell("am", "start", "-n", APP + "/.ShareToComputer", "-a", "android.intent.action.SEND",
          "-t", "text/plain", "--es", "android.intent.extra.TEXT", body)


def private_file(path):
    return adb("exec-out", "run-as", APP, "cat", "files/profile/" + path)


def screenshot(name):
    (REPORT / name).write_bytes(adb("exec-out", "screencap", "-p"))


with tempfile.TemporaryDirectory(prefix="locallink-emulator-pc-") as temporary:
    profile = Path(temporary)
    process = None
    forwarded = reversed_port = False
    log = (REPORT / "desktop.log").open("wb")
    desktop_env = os.environ.copy()
    browser_log = profile / "browser.log"
    linux = sys.platform.startswith("linux")
    if linux:
        opener = profile / "xdg-open"
        opener.write_text('#!/bin/sh\nprintf "%s\\n" "$1" >> "$LL_BROWSER_LOG"\n')
        opener.chmod(0o700)
        desktop_env.update(PATH=temporary + os.pathsep + desktop_env["PATH"], DISPLAY=":test",
                           LL_BROWSER_LOG=str(browser_log))

    def control(command, **fields):
        props = dict(line.split("=", 1) for line in (profile / "control.properties").read_text().splitlines() if "=" in line)
        request = urllib.request.Request("http://127.0.0.1:" + props["port"] + "/control/" + command,
                                         data=urllib.parse.urlencode(fields).encode(),
                                         headers={"Authorization": "Bearer " + props["token"]})
        with urllib.request.urlopen(request, timeout=30) as response:
            return dict(urllib.parse.parse_qsl(response.read().decode(), keep_blank_values=True))

    def history():
        rows = control("history").get("rows", "")
        return [dict(urllib.parse.parse_qsl(row, keep_blank_values=True)) for row in rows.splitlines()]

    def start_pc():
        global process
        process = subprocess.Popen([JAVA, "-Djava.awt.headless=true", "-jar", str(ROOT / "dist/locallink.jar"),
                                    "--profile", str(profile), "serve", "--bind", "0.0.0.0", "--port", "45874",
                                    "--name", "Рабочий ПК", *([] if linux else ["--no-open"])],
                                   stdout=log, stderr=log, env=desktop_env)
        wait_for(lambda: (profile / "control.properties").exists())
        control("status")

    def stop_pc():
        global process
        if process and process.poll() is None:
            process.terminate()
            process.wait(timeout=15)
        process = None

    try:
        start_pc()
        adb("install", "-r", str(APK))
        shell("pm", "clear", APP)
        api = int(shell("getprop", "ro.build.version.sdk").strip())
        if api >= 33:
            shell("pm", "grant", APP, "android.permission.POST_NOTIFICATIONS")
        # ADB forwarding makes the peer look like localhost. Keep its return route alive too.
        adb("forward", "--no-rebind", "tcp:45873", "tcp:45873")
        forwarded = True
        adb("reverse", "--no-rebind", "tcp:45874", "tcp:45874")
        reversed_port = True
        for attempt in range(2):
            if "Status: ok" in shell("am", "start", "-W", "-n", APP + "/.MainActivity"):
                break
        wait_for(lambda: find("resource-id", APP + ":id/connection") is not None)
        screenshot("connection.png")
        code = control("invite")["code"]
        click("resource-id", APP + ":id/connection")
        wait_for(lambda: find("text", "Сканировать QR-код") is not None)
        screenshot("pairing.png")
        shell("pm", "grant", APP, "android.permission.CAMERA")
        click("text", "Сканировать QR-код")
        wait_for(lambda: any("CaptureActivity" in line and "mCurrentFocus" in line
                             for line in shell("dumpsys", "window").splitlines()))
        shell("input", "keyevent", "4")
        wait_for(lambda: find("content-desc", "Код подключения") is not None)
        print("PASS QR scanner opens and returns to pairing")
        click("content-desc", "Код подключения")
        wait_for(lambda: find("content-desc", "Код подключения").get("focused")=="true")
        shell("input", "text", code)
        click("content-desc", "Адрес компьютера")
        wait_for(lambda: find("content-desc", "Адрес компьютера").get("focused")=="true")
        shell("input", "text", "10.0.2.2:45874")
        shell("input", "keyevent", "4")
        assert find("content-desc", "Адрес компьютера").get("text")=="10.0.2.2:45874"
        click("resource-id", "android:id/button1")
        wait_for(lambda: find("text", "Рабочий ПК") is not None)
        assert control("status")["peer"]
        print("PASS APK pairing via AndroidKeyStore and real desktop TLS", flush=True)

        link = "https://example.org/android?lang=ru&mode=test#top"
        share(link)
        row = wait_for(lambda: next((r for r in history() if r["body"] == link), None))
        assert row["kind"] == "link"
        wait_for(lambda: b"state=sent" in private_file("events/" + row["id"] + ".properties"))
        if linux:
            assert browser_log.read_text().splitlines() == [link]
        body = "## Заметка с телефона 🌱\r\n\r\n- **Сохранить** текст\r\n- https://example.org/путь\r\n\r\n`UTF-8` без потерь.\r\n"
        share(body)
        row = wait_for(lambda: next((r for r in history() if r["body"] == body), None))
        pc_body = control("read", id=row["id"])
        assert pc_body["body"] == body
        assert private_file("markdown/" + row["id"] + ".md") == body.encode()
        assert Path(pc_body["path"]).read_bytes() == body.encode()
        if linux:
            assert browser_log.read_text().splitlines() == [link]
        print("PASS ACTION_SEND link and exact UTF-8/CRLF Markdown on both devices", flush=True)
        wait_for(lambda: any("Заметка с телефона" in n.get("text", "") for n in ui().iter("node")))
        screenshot("chat.png")

        reply = "## С компьютера\n\nКириллица и переносы строк.\n\n- **Открыть** заметку\n- Проверить `Markdown`"
        received = control("send", body=reply)
        assert received["state"] == "sent", received
        assert private_file("markdown/" + received["id"] + ".md") == reply.encode()
        wait_for(lambda: any("Кириллица и переносы" in n.get("text", "") for n in ui().iter("node")))
        for node in ui().iter("node"):
            if "Кириллица и переносы" in node.get("text", ""):
                click("text", node.get("text"))
                break
        click("text", "СКОПИРОВАТЬ")
        # Wait for the system clipboard overlay to release the bottom of the screen.
        wait_for(lambda: find("text", "Текст скопирован") is not None)
        def focus_composer():
            field = find("resource-id", APP + ":id/composer")
            if field is None:
                return False
            if field.get("focused") == "true":
                return True
            left, top, right, bottom = map(int, re.findall(r"\d+", field.get("bounds")))
            shell("input", "tap", str(right - 60), str((top + bottom) // 2))
            return False

        wait_for(focus_composer)
        shell("input", "keyevent", "279")  # KEYCODE_PASTE
        wait_for(lambda: find("resource-id", APP + ":id/composer").get("text") == reply)
        shell("input", "keycombination", "113", "29")  # Ctrl+A
        shell("input", "keyevent", "67")
        if "mInputShown=true" in shell("dumpsys", "input_method"):
            shell("input", "keyevent", "4")
        print("PASS Desktop → APK, full text copy and paste without changes", flush=True)

        click("resource-id", APP + ":id/links")
        click("text", link)
        assert find("text", "Открыть в браузере?") is not None
        click("text", "ОТМЕНА")
        click("resource-id", APP + ":id/all")
        print("PASS Link filter and explicit browser confirmation", flush=True)

        # A background receipt must not launch a browser over the current application.
        shell("input", "keyevent", "3")
        background = control("send", body="https://example.net/background")
        assert background["state"] == "sent"
        assert find("resource-id", APP + ":id/root") is None
        assert any(APP in key and "|1|" not in key for key in shell("cmd", "notification", "list").splitlines())
        shell("am", "start", "-n", APP + "/.MainActivity")
        print("PASS Background receipt and notification", flush=True)

        stop_pc()
        offline = "Сообщение при выключенном ПК\nПовторная доставка с тем же ID."
        share(offline)
        wait_for(lambda: find("text", "Повторить") is not None, seconds=35)
        screenshot("retry.png")
        start_pc()
        click("text", "Повторить")
        row = wait_for(lambda: next((r for r in history() if r["body"] == offline), None))
        wait_for(lambda: b"state=sent" in private_file("events/" + row["id"] + ".properties"))
        assert sum(r["body"] == offline for r in history()) == 1
        print("PASS Unavailable PC, retained message, retry and delivery acknowledgement", flush=True)

        shell("am", "force-stop", APP)
        stop_pc()
        start_pc()
        shell("am", "start", "-n", APP + "/.MainActivity")
        wait_for(lambda: find("text", "Рабочий ПК") is not None)
        share("После перезапуска обоих приложений")
        wait_for(lambda: any(r["body"] == "После перезапуска обоих приложений" for r in history()))
        print("PASS Pairing survives restart of both applications", flush=True)
        print("PASS All APK smoke checks; screenshots: " + str(REPORT), flush=True)
    finally:
        stop_pc()
        log.close()
        if forwarded:
            adb("forward", "--remove", "tcp:45873")
        if reversed_port:
            adb("reverse", "--remove", "tcp:45874")
