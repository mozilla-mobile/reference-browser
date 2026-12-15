#!/usr/bin/env python3
# This Source Code Form is subject to the terms of the Mozilla Public
# License, v. 2.0. If a copy of the MPL was not distributed with this
# file, You can obtain one at http://mozilla.org/MPL/2.0/.

"""End-to-end test of the enterprise SSO prototype on a device or an emulator.

Steps:
  1. Start mock_console.py on the host and connect it to the device with "adb reverse".
  2. Install the debug APK (unless --no-install).
  3. Start EnterpriseSsoDebugActivity with auto_sign_in and auto_verify.
  4. Wait until the mock console saw: a v2 login request with a device id, a
     one-time-token redemption with an Android posture, an authorized whoami,
     a refresh, and an authorized whoami with the rotated token.
  5. Read the debug UI with "uiautomator dump" and check that it shows SIGNED_IN.
  6. PrivateBrowsingModeAvailability: the console starts with the value 1 (Disabled).
     Check that the app got the policies, and that a link from another app opens a normal tab.
     Change the value to 2 (Forced) and fetch the policies again. Check that the normal tabs
     were closed, and that a link from another app opens a private tab.
     CAUTION: this closes all the normal tabs of the debug app on the device.
  7. Start the activity with auto_sign_out and check that the console session ended, and that
     private browsing is available again.

Usage: e2e_test.py [--serial emulator-5554] [--port 8765] [--no-install]
Run it from the root of the reference-browser repository.
"""

import argparse
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.request

PACKAGE = "org.mozilla.reference.browser.debug"
ACTIVITY = "org.mozilla.reference.browser.enterprise.EnterpriseSsoDebugActivity"
HERE = os.path.dirname(os.path.abspath(__file__))


def adb(serial, *args, check=True):
    result = subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True)
    if check and result.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout


def console_state(port):
    with urllib.request.urlopen(f"http://127.0.0.1:{port}/test/state", timeout=5) as response:
        return json.load(response)


def wait_for(description, predicate, timeout):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        try:
            last = predicate()
            if last:
                print(f"PASS: {description}")
                return last
        except (OSError, ValueError):
            pass
        time.sleep(1)
    raise AssertionError(f"FAIL: {description} (timeout after {timeout}s)")


def ui_text(serial):
    remote = "/sdcard/window_dump.xml"
    adb(serial, "shell", "uiautomator", "dump", remote)
    with tempfile.TemporaryDirectory() as directory:
        local = os.path.join(directory, "dump.xml")
        adb(serial, "pull", remote, local)
        with open(local, encoding="utf-8") as f:
            return f.read()


def tab_counts(text):
    """Returns (normal, private) from the "tabs:" line of the debug UI, or None."""
    match = re.search(r"tabs: normal=(\d+) private=(\d+)", text)
    return (int(match.group(1)), int(match.group(2))) if match else None


def set_policies(port, policies):
    request = urllib.request.Request(
        f"http://127.0.0.1:{port}/test/policies", data=json.dumps(policies).encode("utf-8"), method="POST"
    )
    with urllib.request.urlopen(request, timeout=5) as response:
        return json.load(response)


def apk_for(serial):
    abi = adb(serial, "shell", "getprop", "ro.product.cpu.abi").strip()
    path = f"app/build/outputs/apk/debug/app-{abi}-debug.apk"
    if not os.path.exists(path):
        raise RuntimeError(f"{path} not found. Run ./gradlew :app:assembleDebug first.")
    return path


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL", "emulator-5554"))
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--no-install", action="store_true")
    parser.add_argument("--timeout", type=int, default=90)
    args = parser.parse_args()
    serial, port = args.serial, args.port

    console = subprocess.Popen(
        [
            sys.executable,
            "-I",
            os.path.join(HERE, "mock_console.py"),
            "--port",
            str(port),
            "--auto-approve",
            "--policies",
            json.dumps({"PrivateBrowsingModeAvailability": 1}),
        ],
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
    )
    try:
        wait_for("mock console is running", lambda: console_state(port) is not None, 10)
        adb(serial, "reverse", f"tcp:{port}", f"tcp:{port}")
        if not args.no_install:
            print(f"Installing {apk_for(serial)}")
            adb(serial, "install", "-r", "-t", apk_for(serial))
        adb(serial, "shell", "am", "force-stop", PACKAGE)

        # The browser can be above the debug UI in the same task. Without --activity-clear-top, Android only brings
        # the task to the front and does not deliver the intent.
        start = ["shell", "am", "start", "-W", "--activity-clear-top", "-n", f"{PACKAGE}/{ACTIVITY}"]
        adb(
            serial,
            *start,
            "--es", "console_url", f"http://localhost:{port}",
            "--es", "email", "nobody@example.com",
            "--ez", "auto_sign_in", "true",
            "--ez", "auto_verify", "true",
        )

        state = wait_for(
            "console got a v2 login request with a device id",
            lambda: (s := console_state(port))["login_requests"] and s,
            args.timeout,
        )
        login = state["login_requests"][-1]
        assert login["target"] == "browser" and login["version"] == "v2", login
        assert re.fullmatch(r"[0-9a-f-]{36}", login["deviceId"]), login
        assert login["email"] == "nobody@example.com", login

        state = wait_for(
            "one-time token redeemed, whoami authorized two times, tokens refreshed one time",
            lambda: (s := console_state(port))["redeem_count"] == 1
            and s["refresh_count"] == 1
            and s["authorized_calls"].count("/api/browser/whoami") == 2
            and s,
            args.timeout,
        )
        posture = state["last_posture"]
        assert posture["os"]["name"] == "Android", posture
        assert posture["clientSessionId"], posture
        # Desktop sends the keys that do not apply as explicit nulls. The console must see the same keys.
        for key in ("machineId", "extensions"):
            assert key in posture and posture[key] is None, f"posture[{key!r}] must be an explicit null: {posture}"
        assert posture["presentEdrs"] == [], posture
        assert state["unauthorized_calls"] == [], state["unauthorized_calls"]
        assert state["rejected_token_requests"] == 0, state
        print("PASS: posture has os.name=Android and a clientSessionId; no unauthorized calls")

        ui = wait_for("debug UI shows SIGNED_IN and verify done", lambda: (
            (t := ui_text(serial)) and "state: SIGNED_IN" in t and "verify: done" in t and t), 30)
        assert "refresh count: 1" in ui, "debug UI does not show refresh count 1"
        assert "user id: 8f14e45f-ceea-467d-9a3e-000000000042" in ui
        print("PASS: debug UI shows the user id and refresh count 1")

        # PrivateBrowsingModeAvailability = 1 (Disabled).
        wait_for(
            "app got the policies at sign-in",
            lambda: (s := console_state(port))["policies_fetches"] >= 1
            and "/api/browser/policies" in s["authorized_calls"],
            30,
        )
        ui = wait_for("debug UI shows private browsing DISABLED", lambda: (
            (t := ui_text(serial)) and "private browsing: DISABLED" in t and t), 30)
        normal_before, private_before = tab_counts(ui)
        assert private_before == 0, f"private tabs exist while private browsing is disabled: {private_before}"

        def view(name):
            # A unique URL, because the app selects an open tab that has the same URL instead of adding a tab.
            url = f"http://localhost:{port}/?e2e={name}-{int(time.time())}"
            adb(serial, "shell", "am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", url, "-p", PACKAGE)
        def debug_ui():
            # The link opens the browser after a delay. Bring the debug UI to the front again before each read.
            adb(serial, *start)
            return ui_text(serial)

        view("disabled")
        wait_for("a link from another app opens a normal tab", lambda: (
            tab_counts(debug_ui()) == (normal_before + 1, 0)), 30)

        # PrivateBrowsingModeAvailability = 2 (Forced).
        set_policies(port, {"PrivateBrowsingModeAvailability": 2})
        adb(serial, *start, "--ez", "fetch_policies", "true")
        wait_for("Forced closes the normal tabs and opens one private tab", lambda: (
            (t := ui_text(serial)) and "private browsing: FORCED" in t and tab_counts(t) == (0, 1)), 30)

        view("forced")
        wait_for("a link from another app opens a private tab", lambda: tab_counts(debug_ui()) == (0, 2), 30)

        adb(serial, *start, "--ez", "auto_sign_out", "true")
        wait_for(
            "sign-out ended the console session",
            lambda: (s := console_state(port))["logout_count"] == 1 and not s["has_session"],
            30,
        )
        wait_for("debug UI shows SIGNED_OUT and private browsing AVAILABLE", lambda: (
            (t := ui_text(serial)) and "state: SIGNED_OUT" in t and "private browsing: AVAILABLE" in t), 30)
        print("\nE2E RESULT: PASS")
        return 0
    except AssertionError as e:
        print(e)
        print("\nE2E RESULT: FAIL")
        return 1
    finally:
        adb(serial, "reverse", "--remove", f"tcp:{port}", check=False)
        console.terminate()
        output, _ = console.communicate(timeout=5)
        log = os.path.join(tempfile.gettempdir(), "enterprise-sso-mock-console.log")
        with open(log, "w") as f:
            f.write(output or "")
        print(f"Mock console log: {log}")


if __name__ == "__main__":
    sys.exit(main())
