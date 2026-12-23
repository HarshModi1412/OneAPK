"""Runs the real One Tap Manager web app inside the phone.

The app's screen opens http://127.0.0.1:8765/smart, so every page, style and
answer comes from the same files the website uses. backend/ and "Smart CafeX"/
are copied, never edited (tools/sync_from_art.py). Whatever a phone needs done
differently from a web host is done here.
"""
import hmac
import json
import os
import secrets
import socket
import threading
import time
from http.cookies import CookieError, SimpleCookie

HOST = "127.0.0.1"
# Fixed, not picked at random: the page keeps the sign-in per address, and the
# port is part of the address.
PORT = 8765
COOKIE = "otm_shell"
START_TIMEOUT = 60

# The Supabase project with the accounts, such as "https://abcd1234.supabase.co". Leave
# it empty here: PhoneServer.kt sets it from assets/supabase.txt, which
# tools/sign_apk.py --supabase adds. So GitHub's builds have none, and its tests, which
# sign up made-up people, cannot reach the real accounts. The address is public; its
# keys are not and never belong in the app. See phone_cloud.py.
# Empty: accounts and data are kept on this phone only.
SUPABASE_PROJECT = ""

# What the website shows about the business. The site has these in its Render
# dashboard, not in git, so fill them in here to make the legal pages match.
# They are public. Never put a key, password or token here: anyone who has the
# app can read this file.
PUBLIC_SETTINGS = {
    "LAUNCH_MODE": "false",      # as in render.yaml: 14-day trial, then a plan
    "AI_LABEL": "",
    "LEGAL_NAME": "",
    "BUSINESS_ADDRESS": "",
    "SUPPORT_EMAIL": "",
    "SUPPORT_PHONE": "",
    "GRIEVANCE_NAME": "",
    "GRIEVANCE_EMAIL": "",
}

_lock = threading.Lock()
_thread = None
_key = secrets.token_urlsafe(32)
_admin_token = secrets.token_urlsafe(32)


class SavedSessions(dict):
    """auth._sessions, kept on disk.

    On the website sign-ins live in the database for SESSION_TTL_DAYS. Without a
    database auth.py keeps them in memory, and Android closes apps all the time,
    so a seller would have to sign in again every time they came back.
    """

    def __init__(self, path: str, days: int):
        super().__init__()
        self._path = path
        self._since = {}
        self._write = threading.Lock()
        try:
            with open(path, encoding="utf-8") as fh:
                rows = json.load(fh)
        except (FileNotFoundError, ValueError):   # first run, or a damaged file: sign in again
            rows = {}
        oldest = time.time() - days * 86400
        for token, (email, since) in rows.items():
            if since > oldest:
                super().__setitem__(token, email)
                self._since[token] = since

    def __setitem__(self, token, email):
        super().__setitem__(token, email)
        self._since[token] = time.time()
        self._save()

    def pop(self, token, *default):
        email = super().pop(token, *default)
        self._since.pop(token, None)
        self._save()
        return email

    def _save(self):
        with self._write:
            tmp = self._path + ".tmp"
            with open(tmp, "w", encoding="utf-8") as fh:
                json.dump({t: [e, self._since.get(t, time.time())] for t, e in list(self.items())}, fh)
            os.replace(tmp, self._path)


def _only_this_app(app):
    """Refuse requests that did not come from our own screen.

    Any app on the phone can reach 127.0.0.1. The screen carries a key that is
    new on every launch; nothing else has it.
    """
    async def guarded(scope, receive, send):
        if scope["type"] == "http" and not _has_key(scope["headers"]):
            await send({"type": "http.response.start", "status": 403,
                        "headers": [(b"content-type", b"text/plain; charset=utf-8")]})
            await send({"type": "http.response.body", "body": b"Open this page from the One Tap Manager app."})
            return
        await app(scope, receive, send)
    return guarded


def _has_key(headers) -> bool:
    for name, value in headers:
        if name == b"cookie":
            try:
                sent = SimpleCookie(value.decode("latin-1")).get(COOKIE)
            except CookieError:
                continue
            if sent and hmac.compare_digest(sent.value.encode(), _key.encode()):
                return True
    return False


def _load_app(files_dir: str):
    # Before the backend is imported: it reads these as it loads.
    os.environ["CAFEX_DATA_DIR"] = files_dir
    os.environ["ADMIN_TOKEN"] = _admin_token      # only for run_scheduled_jobs below
    for name, value in PUBLIC_SETTINGS.items():
        if value:
            os.environ[name] = value

    import android_bootstrap
    android_bootstrap.init(files_dir)
    from backend.core import auth
    if SUPABASE_PROJECT:
        import phone_cloud
        phone_cloud.install(SUPABASE_PROJECT, files_dir)
    else:
        auth._sessions = SavedSessions(os.path.join(files_dir, "sessions.json"), auth.SESSION_TTL_DAYS)
    from backend import main
    if not SUPABASE_PROJECT:
        from backend.core import publicurl
        publicurl.shop_host = lambda: {"base": "", "note": "It is not on the internet yet."}
        return main.app
    import phone_shop
    phone_shop.install(files_dir)
    return phone_shop.watched(main.app)


def start(files_dir: str) -> str:
    """Start the app if it is not running. Returns the key the screen must send."""
    global _thread
    with _lock:
        if _thread is not None and _thread.is_alive():
            return _key
        app = _load_app(files_dir)

        import uvicorn
        sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        if os.name == "posix":
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            sock.bind((HOST, PORT))
        except OSError as e:
            sock.close()
            raise RuntimeError(f"Another app on this phone is using port {PORT}. "
                               "Close other apps and try again.") from e

        server = uvicorn.Server(uvicorn.Config(
            _only_this_app(app), loop="asyncio", http="h11", ws="none", log_level="warning"))
        thread = threading.Thread(target=server.run, kwargs={"sockets": [sock]},
                                  name="phone-server", daemon=True)
        thread.start()
        deadline = time.monotonic() + START_TIMEOUT
        while not server.started:
            if not thread.is_alive() or time.monotonic() > deadline:
                server.should_exit = True
                raise RuntimeError("One Tap Manager could not start.")
            time.sleep(0.05)
        _thread = thread
        return _key


def run_scheduled_jobs(files_dir: str) -> str:
    """The website's own scheduled job (render.yaml, cafe-x-scheduler)."""
    import requests
    r = requests.post(f"http://{HOST}:{PORT}/api/admin/tick", timeout=600,
                      cookies={COOKIE: start(files_dir)}, headers={"X-Admin-Token": _admin_token})
    r.raise_for_status()
    if SUPABASE_PROJECT:
        import phone_shop
        phone_shop.refresh()          # now, because Android may stop the app when this returns
    return r.text


def signed_in_email(files_dir: str) -> str:
    """Whoever signed in last on this phone, or "" when nobody is."""
    start(files_dir)
    if SUPABASE_PROJECT:
        import phone_cloud
        return phone_cloud.current_email()
    from backend.core import auth
    return next(reversed(auth._sessions.values()), "")
