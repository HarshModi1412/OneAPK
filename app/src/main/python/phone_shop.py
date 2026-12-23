"""Puts the seller's shop on the internet, and brings its orders back to the phone.

On the website the shop was served by the same computer as the app. A phone cannot serve
shoppers: it sleeps, and nobody can reach it. So the phone draws the shop's pages with the
web app's own code and sends them to Supabase, where the Cloudflare site (shop-site/ in
this project) shows them to everyone. What shoppers do there waits in Supabase until this
file collects it. The other half is supabase/functions/phone/publish.ts and shop.ts.

Everything happens in one background thread, a round at a time:
  1. collect what shoppers did, and save it in the seller's account
  2. send the pages, prices and stock that changed
  3. only then clear what was collected, so no piece is ever sold twice
"""
import asyncio
import hashlib
import json
import logging
import os
import re
import secrets
import threading
import time

from fastapi import HTTPException

import phone_cloud

SETTLE = 2                # seconds to wait after a change, for the ones that follow it
IN_USE = 120              # seconds after the last tap that the app still counts as open
OFTEN, SELDOM = 60, 900   # seconds between rounds while the app is open, and while it is not
MOST_PRODUCTS = 1000      # with a page of their own; the shop itself lists all of them
SEND_FILES, SEND_CHARS = 40, 1_000_000        # pages in one request

NOT_YET = "It is not on the internet yet."
GOING = "Putting it online now. This takes a minute."
STUCK = "Your last changes are not online yet. They go up when the internet is back."

# What a shop is made of. A change to any of these is sent.
TABLES = {"sites", "products", "product_inventory_map", "inventory"}
SETTINGS = {"commerce_connections", "store_payment_provider"}
PICTURE = re.compile(r"/generated_images/(\w[\w.-]{0,120})")

log = logging.getLogger("phone_shop")
_round = threading.Lock()         # one round at a time
_wake = threading.Event()
_file = ""
_saved: dict = {}                 # shop.json: whose shop, its address, if it is open, and what is left to do
_sent = ""                        # what the shop was made of when it was last sent
_changed = False                  # the seller changed the shop, and it is not online yet
_problem = False                  # the last round did not finish
_last_tap = 0.0
_worker = None
_shared: dict = {}                # picture -> its public address


# ------------------------------------------------------------------ starting

def install(files_dir: str) -> None:
    """Call after phone_cloud.install and after backend.main is imported."""
    global _file, _worker
    from backend.core import chatlink, publicurl, user_store
    _file = os.path.join(files_dir, "shop.json")
    try:
        with open(_file, encoding="utf-8") as fh:
            _saved.update(json.load(fh))
    except (FileNotFoundError, ValueError):       # first run, or a damaged file: start again
        pass

    publicurl.shop_host = host
    publicurl.share_picture = share_picture
    chatlink.token = _chat_token
    phone_cloud.on_change = _written

    save = user_store.update_state

    def update_state(email, patch):
        state = save(email, patch)
        if SETTINGS & patch.keys():
            _shop_changed()
        return state
    user_store.update_state = update_state

    _wake.set()
    _worker = threading.Thread(target=_loop, name="phone-shop", daemon=True)
    _worker.start()


def watched(app):
    """Notice when the app is in use, and have new orders ready when the seller looks."""
    async def noticed(scope, receive, send):
        global _last_tap
        if scope["type"] == "http":
            if time.monotonic() - _last_tap > IN_USE:
                _wake.set()
            _last_tap = time.monotonic()
            if scope["path"] == "/api/store/orders":
                await asyncio.to_thread(_collect_now)
        await app(scope, receive, send)
    return noticed


def _written(table: str) -> None:
    if table in TABLES:
        _shop_changed()
    elif table == "account":
        _wake.set()


def _shop_changed() -> None:
    global _changed
    if threading.current_thread() is not _worker:     # not our own saving of an order
        _changed = True
        _wake.set()


def _loop() -> None:
    wait = 0
    while True:
        if _wake.wait(wait):
            time.sleep(SETTLE)
        refresh()
        wait = OFTEN if _problem or time.monotonic() - _last_tap < IN_USE else SELDOM


def refresh() -> None:
    """One round. Never raises: what did not work is tried again in the next one."""
    global _problem
    from backend.core import errors, user_store
    with _round:
        _wake.clear()
        email = phone_cloud.current_email()
        if not email:
            _problem = False
            return
        try:
            with user_store.job_scope():
                _collect(email)
                _settle(email)
            with user_store.job_scope():      # a new one, to read what was just saved
                _publish(email)
            _finish()
            _problem = False
        except HTTPException as e:            # no internet, or signed out meanwhile
            log.warning("shop: %s", e.detail)
            _problem = True
        except Exception as e:                # noqa: BLE001  the thread must live on
            errors.record(e, where="phone_shop")
            _problem = True


def _switch(email: str) -> None:
    """Another account signed in. An order the last one has not finished waits for its return."""
    def left(who):
        return f"{_file}.{hashlib.sha256(who.encode()).hexdigest()[:16]}"

    if _saved.get("stock") or _saved.get("sums") or _saved.get("trying"):
        os.replace(_file, left(_saved["email"]))
    _saved.clear()
    try:
        with open(left(email), encoding="utf-8") as fh:
            _saved.update(json.load(fh))
        os.remove(left(email))
    except FileNotFoundError:                 # nothing was left, as nearly always
        pass
    _save(**{"collected": [], "trying": 0, "stock": [], "sums": False, **_saved, "email": email, "open": False})


def _save(**changes) -> None:
    if all(name in _saved and _saved[name] == value for name, value in changes.items()):
        return
    _saved.update(changes)
    with open(_file + ".tmp", "w", encoding="utf-8") as fh:
        json.dump(_saved, fh)
    os.replace(_file + ".tmp", _file)


# ------------------------------------------------------- what the screens show

def host() -> dict:
    """Where shops are, for publicurl.shop_host. `pending`: ask again in a moment."""
    address, online = _saved.get("address", ""), _saved.get("open")
    busy = _wake.is_set() or _round.locked()
    if _problem and _changed:
        note = STUCK
    elif not address and "address" in _saved:
        note = NOT_YET
    else:
        note = "" if online else GOING
    return {"base": address, "note": note, "pending": busy and note == GOING}


# ------------------------------------------------------------------ collecting

def _collect_now() -> None:
    """For the Orders page: what is waiting right now, unless a round is busy with it."""
    global _problem
    from backend.core import errors, user_store
    email = phone_cloud.current_email()
    if not email or not _saved.get("open") or not _round.acquire(timeout=3):
        return
    try:
        with user_store.job_scope():
            if _collect(email):
                _wake.set()                   # the new stock has to go online
    except HTTPException:
        _problem = True                       # the page shows what the phone knows
    except Exception as e:                    # noqa: BLE001
        errors.record(e, where="phone_shop orders")
    finally:
        _round.release()


def _collect(email: str) -> int:
    """Save what shoppers did into the account. Answers how many things were new.
    _settle does the rest, which takes longer and which the Orders page need not wait for.

    The signal can go at any moment, so shop.json says what is still to be done:
      collected  rows that are saved, and that Supabase may let go of
      trying     the order being saved: if it turns out to be there, this phone did it
      stock      saved orders whose stock is not all taken yet: the lines left, and what the
                 first of them had in stock before the first try
      sums       sales or reviews were added, and the totals are not made again yet
    """
    global _sent
    from backend.core import cache, store_reviews, storefront
    if _saved.get("email") != email:
        _switch(email)
        _sent = ""
    if not _saved.get("phone"):
        _save(phone=secrets.token_hex(8))     # a second phone on this account has another
    got = phone_cloud._call("shop_inbox", {"phone": _saved["phone"]})
    if _saved.get("address") != got["address"]:
        _sent = ""                            # links on every page start with it
    _save(address=got["address"])

    new = [row for row in got["rows"] if row["id"] not in _saved["collected"]]
    for row in new:
        kind, data, after = row["kind"], row["data"], {}
        if kind == "order":
            order, ours = data["order"], _saved["trying"] == row["id"]
            _save(trying=row["id"])
            if storefront.import_order(email, order, data["customer"]) or ours:
                after = {"stock": [*_saved["stock"], {"order": order, "left": order["items"]}], "sums": True}
                _tell(order, data.get("symbol", ""))
        elif kind == "customer":
            storefront.import_customer(email, data["customer"])
        elif kind == "review":
            store_reviews.import_review(email, data)
            after = {"sums": True}
        elif kind == "visit":
            _visit(email, data)
        elif kind == "cancel":
            _cancel(email, data)
        _save(collected=[*_saved["collected"], row["id"]], trying=0, **after)

    if new:
        cache.clear(email)
    return len(new)


def _settle(email: str) -> None:
    """Take the stock of new orders, and make the totals again."""
    from backend.core import cache, products, replenish, store_reviews, storefront
    if not (_saved["stock"] or _saved["sums"]):
        return
    while _saved["stock"]:
        first, rest = _saved["stock"][0], _saved["stock"][1:]
        if first["left"]:
            item = first["left"][0]
            if "was" not in first:
                first = {**first, "was": products.stock_of(email, item["product_id"], item.get("variant_id"))}
                _save(stock=[first, *rest])
            storefront.import_stock(email, item, first["was"])
            _save(stock=[{"order": first["order"], "left": first["left"][1:]}, *rest])
        else:
            replenish.after_order(email, first["order"])
            _save(stock=rest)
    if _saved["sums"]:
        storefront.sync_sales(email)
        store_reviews.sync(email)
        _save(sums=False)
    cache.clear(email)


def _visit(email: str, data: dict) -> None:
    from backend.core import discounts
    discounts.track(email, data["code"], data["event"], at=data["at"])


def _cancel(email: str, data: dict) -> None:
    from backend.core import cancel_requests, storefront
    order = storefront.get_order(email, data["order_id"])
    if order:
        cancel_requests.raise_request(
            email, kind="order", ref_id=order["id"], ref_no=order.get("order_no", ""),
            reason_code=data["reason_code"], reason_text=data["reason_text"], raised_by="shopper",
            counterparty={"name": order.get("customer_name"), "phone": order.get("phone")})


def _finish() -> None:
    """The account has it all and the new stock is online: Supabase can let go of it."""
    if _saved["collected"]:
        phone_cloud._call("shop_done", {"ids": _saved["collected"]})
        _save(collected=[])


def _tell(order: dict, symbol: str) -> None:
    """The phone's own "New order" notification."""
    try:
        from java import jclass
    except ImportError:                       # not on a phone
        return
    try:
        app = jclass("com.chaquo.python.Python").getPlatform().getApplication()
        jclass("com.onetapmanager.app.worker.OrderNotice").INSTANCE.show(
            app, order["order_no"], order["customer_name"], f"{symbol}{order['total']:,.0f}")
    except Exception as e:                    # noqa: BLE001  the order matters more
        log.warning("no notification: %s", e)


# ------------------------------------------------------------------ publishing

def _publish(email: str) -> None:
    global _sent, _changed
    from backend.core import sitebuilder
    if _sent and _saved.get("open") and not _changed and not _saved["collected"]:
        return
    _changed, changed = False, _changed
    try:
        site = sitebuilder.get_site(email)
        handle = site.get("handle") or ""
        if not (site.get("published") and handle):
            if _saved.get("open"):
                phone_cloud._call("shop_remove")
            _sent = ""
            _save(open=False, handle="")
            return
        if _saved.get("handle") != handle:
            _save(open=False, handle=handle)
        if not _saved["address"]:
            return

        pages, book, made_of = _shop(email, handle, site, _saved["address"])
        if made_of != _sent or not _saved.get("open"):
            _send(handle, pages, book)
        _sent = made_of
        _save(open=True)
    except BaseException:
        _changed = _changed or changed
        raise


def _send(handle: str, pages: dict, book: dict) -> None:
    """Send the pages Supabase does not have yet, some at a time."""
    every, pictures = {}, set()
    for path, draw in pages.items():          # drawn again when sent: together they can be huge
        text = draw()
        every[path] = hashlib.sha256(text.encode()).hexdigest()
        pictures.update(PICTURE.findall(text))
    body = {"handle": handle, "all": every, "pictures": sorted(pictures)}
    got = phone_cloud._call("shop_publish", {**body, "book": book})
    for _ in range(len(pages) + len(pictures) + 1):
        if not (got["need"] or got["more"]):
            return
        files, size = {}, 0
        for path in got["need"][:SEND_FILES]:
            text = pages[path]()
            if files and size + len(text) > SEND_CHARS:
                break
            files[path] = text
            size += len(text)
        got = phone_cloud._call("shop_publish", {**body, "files": files})
    raise RuntimeError("The shop's pages keep changing while they are sent.")


def _shop(email: str, handle: str, site: dict, address: str):
    """The shop's pages (path -> a function that draws it), what the till needs to know,
    and a fingerprint of everything both are made from."""
    from backend import main
    from backend.core import legal_html, products, sitebuilder
    catalogue = products.storefront_payload(email)
    path = sitebuilder.public_path(handle)
    data = sitebuilder.public_site(handle)
    data.pop("seller", None)
    legal = main.storefront_legal_config(handle)

    def page(product=None):
        return main.store_page(handle, site, catalogue, product, address, path, path)

    def policy(slug):
        return legal_html.seller_page(
            shop_name=str(site.get("brand") or "") or handle, handle=handle,
            legal_details=sitebuilder.legal_details(site), slug=slug, base_url=address, store_path=path)

    pages = {
        "index.html": page,
        "site.json": lambda: json.dumps(data, ensure_ascii=False),
        "legal.json": lambda: json.dumps(legal, ensure_ascii=False),
        "sitemap.xml": lambda: main.store_sitemap(handle, catalogue[:MOST_PRODUCTS], address),
        **{f"legal/{slug}.html": lambda slug=slug: policy(slug) for slug in ("privacy", "terms", "refunds")},
        **{f"p/{p['id']}.html": lambda p=p: page(p) for p in catalogue[:MOST_PRODUCTS]},
    }
    book = _book(email, site)
    made_of = json.dumps([address, book, data, legal, site], sort_keys=True, default=str)
    return pages, book, hashlib.sha256(made_of.encode()).hexdigest()


def _book(email: str, site: dict) -> dict:
    """What shop.ts needs to price a cart the way storefront.price_cart does. The public
    cannot read it: unlike the pages it has product codes in it."""
    from backend.core import currency, products, store_payments
    c = site["commerce"]
    ccy = c.get("currency") or "INR"
    upi = store_payments.upi_ready(c)

    def amount(value):
        return round(float(value or 0), 2)

    return {
        "brand": site.get("brand") or "", "currency": ccy, "symbol": currency.symbol(ccy), "tz": _time_zone(),
        **{key: amount(c.get(key)) for key in
           ("shipping_fee", "free_shipping_above", "gst_percent", "min_order", "cod_advance")},
        "gst_inclusive": bool(c.get("gst_inclusive", True)),
        "cod_enabled": bool(c.get("cod_enabled", True)),
        "cod_note": store_payments.describe(c),
        "online_enabled": bool(c.get("online_enabled")) and ccy == "INR" and store_payments.connected(email),
        "upi_enabled": upi,
        "upi_id": store_payments.clean_upi(c.get("upi_id")) if upi else "",
        "products": [{
            "id": p["id"], "name": p["name"], "category": p.get("category") or "", "sku": p.get("sku") or "",
            "image_url": p.get("image_url") or "", "unit_label": p.get("unit_label") or "",
            "price": products.variant_price(p, None), "mrp": products.variant_mrp(p, None),
            "available": products.available_units(p),
            "variants": [{
                "id": v["id"], "key": v.get("key") or "", "label": v.get("label") or "", "sku": v.get("sku") or "",
                "image_url": v.get("image_url") or "", "price": products.variant_price(p, v),
                "mrp": products.variant_mrp(p, v), "available": products.available_units(p, v["id"]),
            } for v in p.get("variants") or []],
        } for p in products.listed_products(email)],
    }


def _time_zone() -> str:
    """The phone's, so an order says the time the seller's clock showed."""
    try:
        from java import jclass
        return str(jclass("java.util.TimeZone").getDefault().getID())
    except ImportError:                       # not on a phone
        return os.environ.get("TZ") or "Asia/Kolkata"


# ----------------------------------------------- links and pictures in messages

def share_picture(url: str):
    """A web address for one of the seller's pictures, for publicurl.share_picture."""
    found = PICTURE.fullmatch(url)
    if not found:
        return None
    name = found[1]
    if name not in _shared:
        _shared[name] = phone_cloud._call("shop_picture", {"name": name})["url"]
    return _shared[name]


def _chat_token(email: str) -> str:
    """chatlink.token, kept in the seller's own account and told to the shop site: the
    website's list of all sellers' links is not something a phone may write to."""
    from backend.core import brandname, chatlink, user_store, whatsapp
    token = user_store.get_key(email, chatlink.USER_KEY) or ""
    if not token:
        token = secrets.token_hex(6)
        user_store.set_key(email, chatlink.USER_KEY, token)
    link = {"token": token, "number": whatsapp._cfg(email).get("number") or "",
            "brand": brandname.name(email) if hasattr(brandname, "name") else ""}
    if _saved.get("chat") != link:
        phone_cloud._call("shop_chat", link)
        _save(chat=link)
    return token
