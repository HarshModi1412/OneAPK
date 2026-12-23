"""Connects the app to the same Supabase accounts and data the website used.

The backend talks to Supabase through db.client() with a secret key. A phone must not
hold that key, so here db.client() hands every request to a small function inside the
Supabase project (supabase/functions/phone), which has the key and only answers for
the account that signed in.
"""
import copy
import json
import os
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from types import SimpleNamespace

import requests
from cryptography.fernet import Fernet, InvalidToken
from fastapi import HTTPException

OFFLINE = "No internet connection. Connect to the internet and try again. Nothing was lost."

_http = requests.Session()
_lock = threading.Lock()
_address = ""
_file = ""
_account: dict = {}      # {"email", "token"}: the one account signed in on this phone
_keys: dict = {}         # email -> Fernet, for what this phone saves

# A trip to Supabase takes a quarter of a second or more, and the backend asks for the same
# few tables again and again: Home made 38 trips, one after another, for 8 answers. Tables
# in the same group are fetched at the same time, and kept until the request ends.
TOGETHER = (
    ("products", "product_aliases", "product_inventory_map", "inventory", "purchase_orders", "sites"),
    ("users", "purchases"),
)
KEEP = 20                # seconds, for background jobs, which can run for minutes
MOST = 1000              # rows Supabase sends in one answer: this many may not be all of them
_pool = ThreadPoolExecutor(8, thread_name_prefix="supabase")
_changes: dict = {}      # table -> how many times this phone has written to it
on_change = None         # called with the table after a write, or "account" after a sign-in (phone_shop.py)


# ------------------------------------------------------------------ talking to it

def _call(op: str, body=None, raw: bytes | None = None, token: str | None = None):
    """One request to the function. Raises an HTTPException the screen can show."""
    headers = {"x-otm-token": token if token is not None else _account.get("token", "")}
    r = _send("POST", f"{_address}/functions/v1/phone?op={op}", headers=headers,
              **({"data": raw} if raw is not None else {"json": body or {}}))
    if r.ok:
        return r.content if raw is not None else r.json()
    try:
        why = r.json().get("error") or ""
    except ValueError:
        why = ""
    if r.status_code == 401 and op != "login":
        _forget()
    raise HTTPException(r.status_code, why or "The database could not answer. Try again in a minute.")


def _send(method: str, url: str, **kw):
    for last in (False, True):
        try:
            return _http.request(method, url, timeout=(10, 120), **kw)
        except requests.ConnectionError as e:
            # One more try: a phone drops idle connections when it sleeps.
            if last:
                raise HTTPException(503, OFFLINE) from e
        except requests.Timeout as e:
            raise HTTPException(503, OFFLINE) from e


# --------------------------------------------------- one trip instead of many

def _kept() -> dict | None:
    """What this request has already read, or None outside a request."""
    from backend.core import user_store
    box = user_store._scope.get()
    return None if box is None else box.setdefault("#phone", {})


def _remembered(kept: dict, name: str):
    """(True, value) when `name` was read in this request and nothing changed it since."""
    changes, at, value = kept.get(name, (None, 0, None))
    return changes == _changes.get(name, 0) and time.monotonic() - at < KEEP, value


def _changed(name: str) -> None:
    with _lock:
        _changes[name] = _changes.get(name, 0) + 1
    if on_change:
        on_change(name)


def _table(kept: dict, table: str, group: tuple) -> list:
    """Every row this account has in `table`, fetching the rest of its group alongside."""
    fresh, rows = _remembered(kept, table)
    if fresh:
        return rows

    def fetch(name):
        # The count from before the trip: a write that lands during it makes this copy old.
        seen = _changes.get(name, 0), time.monotonic()
        return (*seen, _call("rows", {"table": name, "action": "select", "where": []})["data"])

    trips = {name: _pool.submit(fetch, name) for name in group if not _remembered(kept, name)[0]}
    for name, trip in trips.items():
        if name == table or trip.exception() is None:     # a neighbour that failed is asked again later
            kept[name] = trip.result()
    return kept[table][2]


def _select(q: dict) -> list:
    """Rows for one question, from what this request has already read where possible.

    user_state is never kept here: user_store has its own copy per request, and reads
    again exactly when it needs what is stored now.
    """
    group = next((g for g in TOGETHER if q["table"] in g), None)
    kept = _kept()
    simple = "order" not in q and all(how == "eq" and "->>" not in name for name, how, _ in q["where"])
    if q["table"] == "sites":       # by web address means anyone's shop, not only this one's
        simple = simple and all(name == "email" for name, _, _ in q["where"])
    if group is None or kept is None or not simple:
        return _call("rows", q)["data"]
    table = _table(kept, q["table"], group)
    if len(table) >= MOST:
        return _call("rows", q)["data"]
    rows = [r for r in table
            if all(str(r.get(name)) == str(value) for name, _, value in q["where"])]
    return copy.deepcopy(rows[:q["limit"]] if "limit" in q else rows)     # callers edit what they get


# ------------------------------------------------- what db.py expects of a client

class _Query:
    def __init__(self, table: str):
        self._q = {"table": table, "action": "select", "where": []}
        self._count = False

    def select(self, *_columns, count=None):
        self._count = count == "exact"
        return self

    def _write(self, action, row=None, **more):
        self._q.update(action=action, row=row, **more)
        return self

    def insert(self, row):
        return self._write("insert", row)

    def upsert(self, row, on_conflict=None):
        return self._write("upsert", row, on_conflict=on_conflict)

    def update(self, row):
        return self._write("update", row)

    def delete(self):
        return self._write("delete")

    def eq(self, column, value):
        self._q["where"].append([column, "eq", value])
        return self

    def gte(self, column, value):
        self._q["where"].append([column, "gte", value])
        return self

    def order(self, column, desc=False):
        self._q.update(order=column, desc=desc)
        return self

    def limit(self, n):
        self._q["limit"] = n
        return self

    def execute(self):
        # The app's own settings table: nothing in it is for a phone.
        if self._q["table"] == "app_config":
            data = []
        elif self._q["action"] == "select":
            data = _select(self._q)
        else:
            try:
                data = _call("rows", self._q)["data"]
            finally:
                _changed(self._q["table"])
        return SimpleNamespace(data=data, count=len(data) if self._count else None)


class _Files:
    def upload(self, path, file, file_options=None):
        kind = (file_options or {}).get("content-type", "application/octet-stream")
        url = _call("file", {"action": "put", "path": path})["url"]
        if isinstance(file, (bytes, bytearray)):
            r = _send("PUT", url, data=bytes(file), headers={"content-type": kind, "x-upsert": "true"})
        else:
            with open(file, "rb") as fh:
                r = _send("PUT", url, data=fh, headers={"content-type": kind, "x-upsert": "true"})
        _changed(path)
        if not r.ok:
            raise HTTPException(502, "The file could not be saved. Try again in a minute.")

    update = upload

    def download(self, path):
        kept = _kept()
        if kept is not None and _remembered(kept, path)[0]:
            return None                     # this request already found nothing there
        seen = _changes.get(path, 0), time.monotonic()
        url = _call("file", {"action": "get", "path": path})["url"]
        if not url:
            if kept is not None:
                kept[path] = (*seen, None)
            return None
        r = _send("GET", url)
        return r.content if r.ok else None

    def remove(self, paths):
        for path in paths:
            _call("file", {"action": "remove", "path": path})


class _Storage:
    def from_(self, _bucket):
        return _Files()

    def list_buckets(self):
        from backend.core import db
        return [{"name": db.BUCKET}]


_client = SimpleNamespace(table=_Query, storage=_Storage())


class _Cipher:
    """What secrets_store uses to lock and unlock an account's data."""

    def encrypt(self, data: bytes) -> bytes:
        return self._own().encrypt(data)

    def decrypt(self, sealed: bytes) -> bytes:
        try:
            return self._own().decrypt(sealed)
        except InvalidToken:
            pass
        try:                      # saved by the website, with a key that stays in Supabase
            return _call("open", raw=bytes(sealed))
        except HTTPException as e:
            if e.status_code == 422:
                raise InvalidToken from e
            raise

    def _own(self) -> Fernet:
        email = current_email()
        if email not in _keys:
            _keys[email] = Fernet(_call("key")["key"])
        return _keys[email]


# ------------------------------------------------------------------- the account

class _Accounts(dict):
    """The accounts this phone may work for: the one signed in, or none.

    Always true, because the sign-in page asks "are there any accounts at all?" and in
    Supabase there are.
    """

    def __bool__(self):
        return True


def current_email() -> str:
    return _account.get("email", "")


def _remember(email: str, token: str) -> None:
    with _lock:
        _account.clear()
        _account.update(email=email, token=token)
        with open(_file + ".tmp", "w", encoding="utf-8") as fh:
            json.dump(_account, fh)
        os.replace(_file + ".tmp", _file)
    _changed("account")


def _forget() -> None:
    with _lock:
        _account.clear()
        _keys.clear()
        if os.path.exists(_file):
            os.remove(_file)


def _login(email: str, password: str) -> str | None:
    try:
        got = _call("login", {"email": email, "password": password}, token="")
    except HTTPException as e:
        if e.status_code == 401:
            return None
        raise
    _remember(got["email"], got["token"])
    return got["token"]


def _register(email: str, password: str, plan: str = "free") -> None:
    try:
        _call("register", {"email": email, "password": password}, token="")
    except HTTPException as e:
        if e.status_code == 400:
            raise ValueError(e.detail) from e
        raise


def _logout(token: str) -> None:
    if token and token == _account.get("token"):
        try:
            _call("logout")
        except HTTPException:
            pass                  # offline: the phone forgets it, and it expires by itself
        _forget()


def _delete_account(_email: str) -> None:
    _call("delete_account")
    _forget()


def _no_change(*_a, **_k):
    raise HTTPException(403, "This can't be changed from the app.")


def _run(_table, build, *_rest):
    """Replaces db._read and db._write.

    On the website a failed read counts as "nothing saved yet". On a phone, which loses
    signal all the time, the next save would then replace the whole account with
    nothing. Here a failed read stops the request instead.
    """
    return build(_client).execute()


def install(address: str, files_dir: str) -> None:
    """Call after backend.core is importable and before backend.main is imported."""
    global _address, _file
    _address = address.rstrip("/")
    _file = os.path.join(files_dir, "account.json")
    try:
        with open(_file, encoding="utf-8") as fh:
            saved = json.load(fh)
        _account.update(email=saved["email"], token=saved["token"])
    except (FileNotFoundError, ValueError, KeyError):   # first run, or damaged: sign in again
        pass

    import newer_pandas
    from backend.core import auth, db, products, secrets_store, supply, user_store
    db.SUPABASE_ENABLED = True
    db.client = lambda: _client
    db._read = db._write = _run
    products._safe_fetch = supply._safe_fetch = db.fetch_all      # these hid a failed read too
    secrets_store._fernet = _Cipher
    user_store.pickle = newer_pandas
    auth.load_users = lambda: _Accounts({current_email(): ""} if _account else {})
    auth.user_from_token = lambda token: current_email() if token and token == _account.get("token") else None
    auth.login, auth.register, auth.logout = _login, _register, _logout
    auth.delete_account = _delete_account
    auth.set_plan = auth.set_password = auth.start_session = _no_change
