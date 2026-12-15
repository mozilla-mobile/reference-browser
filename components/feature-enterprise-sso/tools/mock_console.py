#!/usr/bin/env python3
# This Source Code Form is subject to the terms of the Mozilla Public
# License, v. 2.0. If a copy of the MPL was not distributed with this
# file, You can obtain one at http://mozilla.org/MPL/2.0/.

"""Mock enterprise console and identity provider for the enterprise SSO prototype.

The behavior is the same as the mock console of desktop Felt
(enterprise-firefox, testing/enterprise/felt_tests.py, ConsoleHttpHandler and
SsoHttpHandler). One server has the two roles.

Flow:
  GET  /sso/login?target&email&deviceId&version=v2  -> 302 /idp/login
  GET  /idp/login                                    -> sign-in form (or 302 with --auto-approve)
  GET  /idp/auth                                     -> sets the IdP cookie, 302 /sso/callback
  GET  /sso/callback                                 -> page with <script id="token_data">
  POST /api/browser/sso/token                        -> one_time_token and refresh_token grants
  GET  /api/browser/whoami|config|policies           -> Bearer token necessary
  POST /sso/logout                                   -> Bearer token necessary, clears the tokens

Test endpoint (not part of the console API):
  GET  /test/state                                   -> JSON summary of what the client did
  POST /test/policies                                -> replaces the policies with the JSON object in the body

Usage: mock_console.py [--port 8765] [--auto-approve] [--expires-in 3600] [--policies '{"DisableTelemetry": true}']
"""

import argparse
import json
import threading
import urllib.parse
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

IDP_COOKIE = "mock_idp_session"
USER_ID = "8f14e45f-ceea-467d-9a3e-000000000042"


class State:
    def __init__(self, expires_in, policies):
        self.lock = threading.Lock()
        self.expires_in = expires_in
        self.policies = policies
        self.one_time_token = None
        self.access_token = ""
        self.refresh_token = ""
        self.login_requests = []
        self.redeem_count = 0
        self.refresh_count = 0
        self.rejected_token_requests = 0
        self.last_posture = None
        self.authorized_calls = []
        self.unauthorized_calls = []
        self.logout_count = 0
        self.policies_fetches = 0

    def summary(self):
        return {
            "login_requests": self.login_requests,
            "redeem_count": self.redeem_count,
            "refresh_count": self.refresh_count,
            "rejected_token_requests": self.rejected_token_requests,
            "last_posture": self.last_posture,
            "authorized_calls": self.authorized_calls,
            "unauthorized_calls": self.unauthorized_calls,
            "logout_count": self.logout_count,
            "has_session": self.access_token != "",
            "policies": self.policies,
            "policies_fetches": self.policies_fetches,
        }


class Handler(BaseHTTPRequestHandler):
    server_version = "MockConsole/1.0"

    @property
    def state(self):
        return self.server.state

    def log_message(self, fmt, *args):
        print("%s %s" % (self.address_string(), fmt % args), flush=True)

    def reply(self, body, status=200, content_type="application/json", headers=None):
        data = body.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(data)

    def redirect(self, location, headers=None):
        self.send_response(302)
        self.send_header("Location", location)
        self.send_header("Content-Length", "0")
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        self.end_headers()

    def check_auth(self, path):
        auth = self.headers.get("Authorization", "")
        parts = auth.split(" ")
        ok = (
            len(parts) == 2
            and parts[0].lower() == "bearer"
            and self.state.access_token != ""
            and parts[1] == self.state.access_token
        )
        (self.state.authorized_calls if ok else self.state.unauthorized_calls).append(path)
        if not ok:
            self.reply("", 401)
        return ok

    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        path = parsed.path
        query = urllib.parse.parse_qs(parsed.query)
        with self.state.lock:
            if path == "/sso/login":
                if "deviceId" not in query or query.get("version") != ["v2"]:
                    self.reply("", 403)
                    return
                self.state.login_requests.append({k: v[0] for k, v in query.items()})
                self.redirect("/idp/login")
            elif path == "/idp/login":
                if self.server.auto_approve:
                    self.redirect("/idp/auth")
                    return
                self.reply(
                    "<!DOCTYPE html><html><head><meta name='viewport' content='width=device-width'>"
                    "<title>Mock IdP</title></head><body><h1>Mock identity provider</h1>"
                    "<form action='/idp/auth'><input name='login' value='nobody'>"
                    "<input type='password' name='password' value='secret'>"
                    "<input type='submit' id='submit' value='Authenticate'></form></body></html>",
                    content_type="text/html",
                )
            elif path == "/idp/auth":
                self.redirect(
                    "/sso/callback?code=" + uuid.uuid4().hex,
                    headers={"Set-Cookie": f"{IDP_COOKIE}={uuid.uuid4().hex}; Path=/; SameSite=Lax"},
                )
            elif path == "/sso/callback":
                self.state.one_time_token = str(uuid.uuid4())
                data = json.dumps(
                    {
                        "one_time_token": self.state.one_time_token,
                        "user_id": USER_ID,
                        "email": "nobody@example.com",
                        "posture": {"edr_agents": []},
                    }
                )
                self.reply(
                    "<!DOCTYPE html><html><head><title>Callback</title>"
                    f'<script id="token_data" type="application/json">{data}</script>'
                    "</head><body><h1>Welcome!</h1></body></html>",
                    content_type="text/html",
                )
            elif path == "/api/browser/whoami":
                if self.check_auth(path):
                    self.reply(json.dumps({"id": USER_ID, "email": "nobody@example.com", "name": "moz user"}))
            elif path == "/api/browser/config":
                if self.check_auth(path):
                    self.reply(json.dumps({"learn_more_url": "https://example.com/learn-more"}))
            elif path == "/api/browser/policies":
                if self.check_auth(path):
                    self.state.policies_fetches += 1
                    self.reply(json.dumps({"policies": self.state.policies}))
            elif path == "/test/state":
                self.reply(json.dumps(self.state.summary()))
            elif path == "/":
                self.reply("<html><body>Mock console</body></html>", content_type="text/html")
            else:
                self.reply("", 404)

    def do_POST(self):
        path = urllib.parse.urlparse(self.path).path
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length).decode("utf-8") if length else ""
        with self.state.lock:
            if path == "/api/browser/sso/token":
                payload = json.loads(raw)
                grant = payload.get("grant_type")
                if grant == "one_time_token":
                    valid = (
                        self.state.one_time_token is not None
                        and payload.get("one_time_token") == self.state.one_time_token
                        and payload.get("posture") is not None
                    )
                    if valid:
                        self.state.one_time_token = None  # Single use.
                        self.state.redeem_count += 1
                elif grant == "refresh_token":
                    valid = self.state.refresh_token != "" and payload.get("refresh_token") == self.state.refresh_token
                    if valid:
                        self.state.refresh_count += 1
                else:
                    valid = False
                if not valid:
                    self.state.rejected_token_requests += 1
                    self.reply("", 401)
                    return
                if payload.get("posture") is not None:
                    self.state.last_posture = payload["posture"]
                self.state.access_token = str(uuid.uuid4())
                self.state.refresh_token = str(uuid.uuid4())
                self.reply(
                    json.dumps(
                        {
                            "access_token": self.state.access_token,
                            "token_type": "Bearer",
                            "expires_in": self.state.expires_in,
                            "refresh_token": self.state.refresh_token,
                            "posture": {"edr_agents": []},
                        }
                    )
                )
            elif path == "/sso/logout":
                if self.check_auth(path):
                    self.state.logout_count += 1
                    self.state.access_token = ""
                    self.state.refresh_token = ""
                    self.reply("null")
            elif path == "/test/policies":
                policies = json.loads(raw)
                if not isinstance(policies, dict):
                    self.reply("", 400)
                    return
                self.state.policies = policies
                self.reply(json.dumps(self.state.summary()))
            else:
                self.reply("", 404)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--auto-approve", action="store_true", help="skip the IdP sign-in form")
    parser.add_argument("--expires-in", type=int, default=3600, help="access token lifetime in seconds")
    parser.add_argument("--policies", type=json.loads, default={"DisableTelemetry": True}, help="policies JSON object")
    args = parser.parse_args()

    server = ThreadingHTTPServer(("127.0.0.1", args.port), Handler)
    server.state = State(args.expires_in, args.policies)
    server.auto_approve = args.auto_approve
    print(f"Mock console on http://127.0.0.1:{args.port} (auto-approve={args.auto_approve})", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
