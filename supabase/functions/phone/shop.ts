// The public side of a shop: what shoppers can do. Reached through the Cloudflare site
// (shop-site/), as /phone/shop/<shop>/<action>. Anyone on the internet can call this.
//
// The rules and messages are those of backend/core/storefront.py, discounts.py,
// store_payments.py and store_reviews.py in the web app. Two things differ, on purpose:
//  * Nothing here writes to the seller's account (user_state). The phone saves that row whole
//    and would erase it. What shoppers do is added to shop_records, and the phone collects it.
//  * A guest sees only the orders placed in their own browser, and claiming earlier guest
//    orders needs the phone number they were placed with.
//
// Reading order matters: first what is waiting, then what the phone has saved. The phone saves
// before it clears, so in this order an order can be seen twice but never missed.

import {
  base64url, count, hash, HASH_ROUNDS, json, limit, matches, note, open, ownKey, Refused, rest, send, sha256,
} from "./common.ts";

const ACCOUNT_DAYS = 180;            // how long a shopper stays signed in
const MOST_WAITING = 900;            // orders a phone has not collected before the shop pauses
const MOST_ASKED = 64 * 1024;

interface Shop { email: string; handle: string; book: any }
interface Row { id: number; kind: string; key: string; data: any }
interface Session { key: string; data: any }

export async function shop(req: Request, path: string): Promise<Response> {
  try {
    const [handle, action = "", extra = ""] = path.split("/").map(decodeURIComponent);
    const ip = req.headers.get("x-shopper-ip") || (req.headers.get("x-forwarded-for") ?? "").split(",")[0].trim() || "unknown";
    if (handle === "w" && req.method === "GET") return json(await chatLink(action, extra, ip));

    const work = ACTIONS[`${req.method} ${action}`];
    if (!work) throw new Refused(404, "Not Found");
    const here = await find(handle);
    const token = (req.headers.get("x-store-token") ?? "").trim().slice(0, 200);
    const body = req.method === "POST" ? await asked(req) : Object.fromEntries(new URL(req.url).searchParams);
    const answer = json(await work(here, body, token, ip));
    answer.headers.set("cache-control", "no-store");
    return answer;
  } catch (e) {
    if (e instanceof Refused) return json({ detail: e.message }, e.status);
    if (e instanceof URIError) return json({ detail: "Not Found" }, 404);
    console.error(e);
    return json({ detail: "The shop could not answer. Try again in a minute." }, 502);
  }
}

const ACTIONS: Record<string, (shop: Shop, body: any, token: string, ip: string) => Promise<unknown>> = {
  "POST register": register, "POST login": login, "POST logout": logout, "GET me": me,
  "POST cart": cart, "POST pay": pay, "POST order": order,
  "GET reviews": (shop, body, token) => reviews(shop, String(body.product_id ?? ""), token),
  "POST reviews": review, "POST visit": visit, "POST cancel-request": cancel,
  "POST forgot": forgot, "POST reset": reset,
};

async function asked(req: Request): Promise<any> {
  const text = await req.text();
  if (text.length > MOST_ASKED) throw new Refused(413, "That is too much to send at once.");
  try {
    const body = JSON.parse(text || "{}");
    if (body && typeof body === "object" && !Array.isArray(body)) return body;
  } catch { /* said below */ }
  throw new Refused(400, "That could not be read.");
}

// ---------------------------------------------------------------- reading a shop

async function find(raw: string): Promise<Shop> {
  const handle = raw.toLowerCase();
  if (!/^[a-z0-9-]{3,40}$/.test(handle)) throw new Refused(404, "No store at this address.");
  const [[site], records] = await Promise.all([
    rest(`sites?handle=eq.${handle}&select=email,published`),
    rest(`shop_records?kind=eq.site&key=eq.${handle}&select=email,data`),
  ]);
  if (!site) throw new Refused(404, "No store at this address.");
  const record = records.find((row: any) => row.email === site.email);
  if (!site.published || !record) throw new Refused(404, "This store is not open yet.");
  return { email: site.email, handle, book: record.data.book };
}

const at = (shop: Shop) => `email=eq.${encodeURIComponent(shop.email)}`;

/** What shoppers did that the phone has not collected yet, oldest first. */
const waiting = (shop: Shop, ...kinds: string[]): Promise<Row[]> =>
  rest(`shop_records?${at(shop)}&kind=in.(${kinds})&select=id,kind,key,data&order=id.asc`);

/** Parts of the seller's saved account. Read after waiting(), never before. */
async function saved(shop: Shop, ...keys: string[]): Promise<any> {
  const [row] = await rest(`user_state?${at(shop)}&select=${keys.map((key) => `${key}:state->${key}`)}`);
  return row ?? {};
}

const add = (shop: Shop, kind: string, key: string, data: unknown, more = {}): Promise<Row[]> =>
  rest("shop_records", send("POST", { email: shop.email, kind, key, data, ...more }));

/** The same, but quietly nothing when it is there already. */
function addOnce(shop: Shop, kind: string, key: string, data: unknown) {
  const options = send("POST", { email: shop.email, kind, key, data });
  options.headers.prefer = "resolution=ignore-duplicates";
  return rest("shop_records?on_conflict=email,kind,key", options);
}

/** Answers the row if this call is the one that removed it. */
const drop = (row: { id: number }): Promise<Row[]> => rest(`shop_records?id=eq.${row.id}`, send("DELETE"));

function customers(account: any, rows: Row[]): Map<string, any> {
  const all = new Map((account.store_customers ?? []).map((c: any) => [c.id, c]));
  for (const { data } of rows) {
    if (!data.customer) continue;
    const old: any = all.get(data.customer.id);
    // An order remembers the customer as they were. It must not undo a password set since.
    all.set(data.customer.id, { ...old, ...data.customer, password: data.customer.password || old?.password || "" });
  }
  return all as Map<string, any>;
}

function orders(account: any, rows: Row[]): any[] {
  const all = [...(account.store_orders ?? [])], known = new Set(all.map((o) => o.id));
  for (const row of rows) if (row.kind === "order" && !known.has(row.data.order.id)) all.push(row.data.order);
  return all.sort((a, b) => (a.created_at < b.created_at ? 1 : -1));
}

// ---------------------------------------------------------------- small helpers

const text = (v: unknown, most: number) => String(v ?? "").trim().slice(0, most);
const lower = (v: unknown) => text(v, 200).toLowerCase();
const digits = (v: unknown) => String(v ?? "").replace(/\D/g, "");
const phoneOf = (v: unknown) => String(v ?? "").replace(/[^0-9+]/g, "").slice(0, 16);
const random = (size: number) => [...crypto.getRandomValues(new Uint8Array(size))].map((b) => b.toString(16).padStart(2, "0")).join("");
const isEmail = (v: string) => /^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(v);

/** Two decimals, rounded as Python's round() does, so both sides agree to the paisa. */
function money(v: unknown): number {
  const x = Number(v) || 0;
  if (Number.isInteger(x * 8) && x * 8 % 2) {          // exactly halfway: to the even side
    const down = Math.floor(x * 100);
    return (down % 2 ? down + 1 : down) / 100;
  }
  return Number(x.toFixed(2));
}

/** The seller's own wall clock, "2026-12-23T15:41:12.345", as the app writes every time. */
function now(shop: Shop): string {
  const t = new Date();
  try {
    const local = new Intl.DateTimeFormat("sv-SE", { timeZone: shop.book.tz, dateStyle: "short", timeStyle: "medium" });
    return `${local.format(t).replace(" ", "T")}.${String(t.getMilliseconds()).padStart(3, "0")}`;
  } catch {                                             // no such time zone
    return t.toISOString().slice(0, 23);
  }
}

// ---------------------------------------------------------------- shopper accounts

const shown = (c: any) => ({
  id: c.id, name: c.name ?? "", email: c.email ?? "", phone: c.phone ?? "", address: c.address ?? {},
  guest: !!c.guest && !c.password, created_at: c.created_at,
});

/** A signed-in shopper's session holds {customer_id}. A guest's holds {customer, orders}: what
 *  they typed and what they ordered here, and nothing older under the same phone number. */
async function begin(shop: Shop, data: any): Promise<string> {
  const token = base64url(crypto.getRandomValues(new Uint8Array(24)));
  await add(shop, "session", await sha256(token), data);
  if (Math.random() < 0.02) {
    const old = new Date(Date.now() - ACCOUNT_DAYS * 86_400_000).toISOString();
    await rest(`shop_records?${at(shop)}&kind=in.(session,intent)&created_at=lt.${encodeURIComponent(old)}`, { method: "DELETE" });
  }
  return token;
}

async function sessionOf(shop: Shop, token: string): Promise<Session | null> {
  if (!token) return null;
  const since = encodeURIComponent(new Date(Date.now() - ACCOUNT_DAYS * 86_400_000).toISOString());
  const [row] = await rest(`shop_records?${at(shop)}&kind=eq.session&key=eq.${await sha256(token)}&created_at=gte.${since}&select=key,data`);
  return row ?? null;
}

async function register(shop: Shop, body: any, _token: string, ip: string) {
  await count(`shop_join:${ip}`, 10, 60);
  await count(`shop_join:${shop.email}`, 200, 60);
  const email = lower(body.email), password = String(body.password ?? "");
  if (!isEmail(email)) throw new Refused(400, "Enter a valid email address.");
  if (password.length < 6) throw new Refused(400, "Use a password of at least 6 characters.");

  const rows = await waiting(shop, "customer", "order");
  const all = [...customers(await saved(shop, "store_customers"), rows).values()];
  const old = all.find((c) => lower(c.email) === email);
  if (old?.password) throw new Refused(400, "An account with that email already exists here — log in instead.");
  const phone = phoneOf(body.phone), name = text(body.name, 80);
  if (old && (!digits(phone) || digits(old.phone).slice(-10) !== digits(phone).slice(-10))) {
    // Without this, anyone who knows a shopper's email could read their orders and address.
    throw new Refused(400, "You have ordered here before with that email. Enter the phone number you used then, to keep your orders.");
  }
  const customer = {
    id: random(8), address: {}, created_at: now(shop), ...old, email, name: old?.name || name, phone: old?.phone || phone,
    password: await hash(password), password_set: true, guest: false,
  };
  try {
    await add(shop, "customer", `joined:${email}`, { customer });
  } catch (e) {
    if (e instanceof Refused && e.status === 409) throw new Refused(400, "An account with that email already exists here — log in instead.");
    throw e;
  }
  return { token: await begin(shop, { customer_id: customer.id }), customer: shown(customer) };
}

async function login(shop: Shop, body: any, _token: string, ip: string) {
  const email = lower(body.email), who = [`shop_fail:${shop.email}:${email}`, `shop_fail:${ip}`];
  await limit(who[0], 10, 15);
  await limit(who[1], 60, 15);
  const rows = await waiting(shop, "customer", "order");
  const all = [...customers(await saved(shop, "store_customers"), rows).values()];
  const customer = all.find((c) => lower(c.email) === email);
  // A made-up hash when there is no such account, so both answers take as long.
  const stored = customer?.password || `pbkdf2$${HASH_ROUNDS}$${"00".repeat(16)}$${"00".repeat(32)}`;
  if (!(await matches(String(body.password ?? ""), stored)) || !customer?.password) {
    await Promise.all(who.map(note));
    if (customer && !customer.password) {
      throw new Refused(401, "You have ordered here as a guest but never set a password. Choose “Create account” and use the same phone number.");
    }
    throw new Refused(401, "Wrong email or password.");
  }
  return { token: await begin(shop, { customer_id: customer.id }), customer: shown(customer) };
}

async function logout(shop: Shop, _body: any, token: string) {
  if (token) await rest(`shop_records?${at(shop)}&kind=eq.session&key=eq.${await sha256(token)}`, { method: "DELETE" });
  return { ok: true };
}

/** Who a session belongs to and which orders they may see, or null. */
function known(session: Session | null, account: any, rows: Row[]): { customer: any; orders: any[] } | null {
  if (!session) return null;
  const all = orders(account, rows), { customer_id, customer, orders: ids } = session.data;
  if (customer) return { customer, orders: all.filter((o) => ids.includes(o.id)) };
  const found = customers(account, rows).get(customer_id);
  return found ? { customer: found, orders: all.filter((o) => o.customer_id === customer_id) } : null;
}

async function me(shop: Shop, _body: any, token: string) {
  const session = await sessionOf(shop, token);
  const rows = session ? await waiting(shop, "customer", "order", "cancel") : [];
  const account = session ? await saved(shop, "store_customers", "store_orders", "cancel_requests") : {};
  const who = known(session, account, rows);
  if (!who) throw new Refused(401, "Log in to continue.");
  const asking = new Set([
    ...(account.cancel_requests ?? []).filter((r: any) => r.status === "requested").map((r: any) => r.ref_id),
    ...rows.filter((row) => row.kind === "cancel").map((row) => row.data.order_id),
  ]);
  return { customer: shown(who.customer), orders: who.orders.map((o) => ({ ...o, cancel_requested: asking.has(o.id) })) };
}

async function forgot(shop: Shop) {
  return {
    ok: false, email_ready: false,
    message: `${shop.book.brand || "This store"} has not set up password emails yet. Message the shop directly and they ` +
      "will sort it out for you — or just check out as a guest, which needs no account.",
  };
}

async function reset() {
  throw new Refused(400, "That reset link is no longer valid. Message the shop and they will help you.");
}

// ---------------------------------------------------------------- pricing a cart

/** How many of each product, or of one variant, are spoken for by waiting orders. */
function spokenFor(rows: Row[]): Map<string, number> {
  const out = new Map<string, number>();
  for (const row of rows) {
    if (row.kind !== "order") continue;
    for (const item of row.data.order.items) {
      const what = `${item.product_id}/${item.variant_id ?? ""}`;
      out.set(what, (out.get(what) ?? 0) + item.qty);
    }
  }
  return out;
}

function price(shop: Shop, lines: unknown, coupon: unknown, account: any, rows: Row[]) {
  const c = shop.book, items: any[] = [], issues: any[] = [], gone = spokenFor(rows);
  for (const line of (Array.isArray(lines) ? lines : []).slice(0, 60)) {
    const id = text(line?.product_id, 80), wanted = text(line?.variant_id, 80);
    let qty = Math.min(Math.trunc(Number(line?.qty)) || 0, 100_000);
    if (qty <= 0) continue;
    const product = (c.products ?? []).find((p: any) => p.id === id);
    if (!product) { issues.push({ product_id: id, reason: "unavailable" }); continue; }
    let sold = product;
    if (product.variants.length) {
      sold = wanted && product.variants.find((v: any) => v.id === wanted || v.key === wanted);
      if (!sold) { issues.push({ product_id: id, name: product.name, reason: "choose_variant" }); continue; }
    }
    const variant_id = product.variants.length ? sold.id : "", label = product.variants.length ? sold.label : "";
    const name = label ? `${product.name} — ${label}` : product.name, what = `${id}/${variant_id}`;
    if (sold.available !== null) {
      const left = Math.max(0, sold.available - (gone.get(what) ?? 0));
      if (!left) { issues.push({ product_id: id, variant_id, name, reason: "out_of_stock" }); continue; }
      if (qty > left) {
        issues.push({ product_id: id, variant_id, name, reason: "reduced", available: left });
        qty = left;
      }
      gone.set(what, (gone.get(what) ?? 0) + qty);
    }
    const unit = money(sold.price);
    items.push({
      product_id: id, variant_id, variant_label: label, sku: sold.sku || product.sku || "", name: product.name,
      display_name: name, category: product.category, image_url: sold.image_url || product.image_url || "",
      unit_price: unit, mrp: sold.mrp ? money(sold.mrp) : null, qty, line_total: money(unit * qty),
      unit_label: product.unit_label,
    });
  }

  const subtotal = money(items.reduce((sum, i) => sum + i.line_total, 0));
  let discount = 0, code = "", coupon_error = "";
  if (text(coupon, 60) && items.length) {
    const checked = check(shop, coupon, subtotal, account, rows);
    if (checked.error) coupon_error = checked.error; else { discount = checked.amount; code = checked.code; }
  }
  // Free delivery looks at the price before the code: using the shop's code must not cost it.
  const goods = money(subtotal - discount);
  const shipping = items.length && c.shipping_fee && (!c.free_shipping_above || subtotal < c.free_shipping_above) ? money(c.shipping_fee) : 0;
  const gst = money(c.gst_percent);
  const tax = !gst ? 0 : c.gst_inclusive ? money(goods - goods / (1 + gst / 100)) : money(goods * gst / 100);
  const total = money(goods + shipping + (c.gst_inclusive ? 0 : tax));
  return {
    items, issues, subtotal, shipping, discount, coupon: code, coupon_error, gst_percent: gst,
    gst_inclusive: c.gst_inclusive, tax, total, currency: c.currency, min_order: money(c.min_order),
    free_shipping_above: money(c.free_shipping_above), cod_enabled: c.cod_enabled, online_enabled: c.online_enabled,
    cod_advance: money(c.cod_advance), cod_note: c.cod_note, upi_enabled: c.upi_enabled, upi_id: c.upi_id,
    due: { prepaid: due(c, total, "prepaid"), cod: due(c, total, "cod"), upi: due(c, total, "upi") },
  };
}

/** What is paid online now, and what is left for the courier. */
function due(c: any, total: number, payment: string): any {
  if (payment === "prepaid") return { online: total, on_delivery: 0, kind: "prepaid" };
  if (payment === "upi") return { online: 0, on_delivery: 0, kind: "upi", upi: total };
  const advance = Math.min(money(c.cod_advance), total);
  if (advance > 0) return { online: advance, on_delivery: money(total - advance), kind: "cod_advance" };
  return { online: 0, on_delivery: total, kind: "cod" };
}

const codeOf = (v: unknown) => String(v ?? "").toUpperCase().replace(/[^A-Z0-9-]/g, "").slice(0, 24);

function check(shop: Shop, raw: unknown, subtotal: number, account: any, rows: Row[]): { code: string; amount: number; error?: string } {
  const code = codeOf(raw), codes = account.discount_codes ?? {}, no = (error: string) => ({ code, amount: 0, error });
  if (!code) return no("Enter a code.");
  const found = Object.hasOwn(codes, code) ? codes[code] : null;
  if (!found) return no("That code is not valid for this shop.");
  if (found.redeemed_at || rows.some((row) => row.kind === "order" && row.data.order.coupon === code)) return no("That code has already been used.");
  if (String(found.valid_until ?? "") < now(shop).slice(0, 10)) return no("That code has expired.");
  const least = Number(found.min_order) || 0;
  if (least && subtotal < least) return no(`This code works on orders of ${shop.book.symbol}${Math.round(least).toLocaleString("en-US")} or more.`);
  const value = Number(found.value) || 0;
  const off = found.kind === "none" ? 0 : money(Math.min(found.kind === "percent" ? subtotal * value / 100 : value, Math.max(0, subtotal)));
  if (off <= 0 && found.kind !== "none") return no("Add something to your bag first.");
  return { code, amount: off };
}

/** Price a cart from what is known now. Counts codes that do not exist, so they cannot be guessed. */
async function priced(shop: Shop, body: any, ip: string, rows: Row[], account: any) {
  const guesses = [`shop_code:${ip}`, `shop_code:${shop.email}`], typed = text(body.coupon, 60);
  if (typed) { await limit(guesses[0], 20, 10); await limit(guesses[1], 1000, 10); }
  const out = price(shop, body.lines, typed, account, rows);
  if (typed && !Object.hasOwn(account.discount_codes ?? {}, codeOf(typed))) await Promise.all(guesses.map(note));
  if (out.coupon && !account.discount_codes[out.coupon].applied_at) await addOnce(shop, "visit", `applied:${out.coupon}`, { code: out.coupon, event: "applied", at: now(shop).slice(0, 19) });
  return out;
}

async function cart(shop: Shop, body: any, _token: string, ip: string) {
  const rows = await waiting(shop, "order");
  return priced(shop, body, ip, rows, body.coupon ? await saved(shop, "discount_codes") : {});
}

// ---------------------------------------------------------------- paying online

/** The seller's own Razorpay keys. They are only ever used here. */
async function keysOf(shop: Shop, account: any): Promise<{ key_id: string; key_secret: string } | null> {
  const sealed = account.commerce_connections?.razorpay_store?.enc;
  if (!sealed) return null;
  const plain = JSON.parse(new TextDecoder().decode(await open(new TextEncoder().encode(sealed), await ownKey(shop.email))));
  return plain.key_id && plain.key_secret ? plain : null;
}

/** What exactly is being paid for, so a payment cannot be used for another cart. */
const fingerprint = (cart: any, payment: string) => sha256(JSON.stringify([
  payment, cart.total, cart.coupon, cart.items.map((i: any) => [i.product_id, i.variant_id, i.qty, i.unit_price]),
]));

async function pay(shop: Shop, body: any, _token: string, ip: string) {
  await count(`shop_pay:${ip}`, 30, 10);
  await count(`shop_pay:${shop.email}`, 300, 10);
  const rows = await waiting(shop, "order");
  const account = await saved(shop, "discount_codes", "commerce_connections");
  const cart = await priced(shop, body, ip, rows, account);
  if (!cart.items.length) throw new Refused(400, "Your cart is empty.");
  if (body.coupon && cart.coupon_error) throw new Refused(400, cart.coupon_error);
  const payment = body.payment === "prepaid" ? "prepaid" : "cod", owed = cart.due[payment];
  if (owed.online <= 0) throw new Refused(400, "Nothing to pay online for this order.");
  if (payment === "cod" && !cart.cod_enabled) throw new Refused(400, "Cash on delivery is not available for this store.");
  if (payment === "prepaid" && !cart.online_enabled) throw new Refused(400, "Online payment is not available for this store.");
  const keys = await keysOf(shop, account);
  if (!keys || cart.currency !== "INR") throw new Refused(400, "This store has not connected a payment gateway yet.");
  const amount = Math.round(owed.online * 100);
  if (amount < 100) throw new Refused(400, "The amount is too small to take online.");

  const res = await fetch(`${Deno.env.get("RAZORPAY_API") || "https://api.razorpay.com"}/v1/orders`, {
    method: "POST",
    headers: { "content-type": "application/json", authorization: `Basic ${btoa(`${keys.key_id}:${keys.key_secret}`)}` },
    body: JSON.stringify({
      amount, currency: "INR", receipt: `otm_${shop.handle.slice(0, 16)}_${amount}`,
      notes: { store: shop.handle, note: payment === "cod" ? "advance" : "full" },
    }),
  });
  if (!res.ok) {
    console.error("razorpay", res.status, (await res.text()).slice(0, 200));
    throw new Refused(400, "The payment could not be started. Try again, or choose another way to pay.");
  }
  const { id } = await res.json();
  await add(shop, "intent", id, { amount, payment, fingerprint: await fingerprint(cart, payment) });
  return { key_id: keys.key_id, order_id: id, amount, currency: "INR", due: owed, brand: shop.book.brand || shop.handle, total: cart.total };
}

/** The payment this order says it made, once Razorpay's signature proves it. Else null. */
async function proven(shop: Shop, body: any, account: any, cart: any, payment: string): Promise<Row | null> {
  const id = text(body.razorpay_order_id, 64), paid = text(body.razorpay_payment_id, 64), signature = text(body.razorpay_signature, 128);
  if (!id || !paid || !/^[0-9a-f]{64}$/.test(signature)) return null;
  const [intent] = await rest(`shop_records?${at(shop)}&kind=eq.intent&key=eq.${encodeURIComponent(id)}&select=id,kind,key,data`);
  const keys = await keysOf(shop, account);
  if (!intent || !keys || intent.data.amount !== Math.round(due(shop.book, cart.total, payment).online * 100) ||
    intent.data.payment !== payment || intent.data.fingerprint !== await fingerprint(cart, payment)) return null;
  const secret = await crypto.subtle.importKey("raw", new TextEncoder().encode(keys.key_secret), { name: "HMAC", hash: "SHA-256" }, false, ["verify"]);
  const sent = Uint8Array.from(signature.match(/../g)!, (h) => parseInt(h, 16));
  return await crypto.subtle.verify("HMAC", secret, sent, new TextEncoder().encode(`${id}|${paid}`)) ? intent : null;
}

// ---------------------------------------------------------------- placing an order

/** A real customer record for someone without an account: theirs from last time, or a new one. */
function guestOf(shop: Shop, all: Map<string, any>, name: string, phone: string, email: string) {
  if (digits(phone).length < 10) throw new Refused(400, "Enter a valid 10-digit phone number.");
  const list = [...all.values()];
  const old = (email && list.find((c) => lower(c.email) === email)) || list.find((c) => digits(c.phone) === digits(phone));
  // Giving a phone number proves nothing, so it never opens an account that has a password.
  if (old?.password) throw new Refused(400, "An account already uses that phone or email. Log in to place an order for it.");
  if (old) return { ...old, name: old.name || name, email: old.email || (isEmail(email) ? email : "") };
  return {
    id: random(8), email: isEmail(email) ? email : "", password: "", password_set: false, guest: true, name,
    phone: phoneOf(phone), address: {}, created_at: now(shop),
  };
}

async function order(shop: Shop, body: any, token: string, ip: string) {
  await count(`shop_order:${ip}`, 30, 60);
  await count(`shop_order:${shop.email}`, 300, 60);
  const book = shop.book, session = await sessionOf(shop, token);
  const rows = await waiting(shop, "order", "customer");
  if (rows.length >= MOST_WAITING) throw new Refused(503, "This store is not accepting orders right now.");
  const account = await saved(shop, "store_customers", "store_orders", "discount_codes", "commerce_connections");

  const typed = body.address && typeof body.address === "object" ? body.address : {};
  const all = customers(account, rows), guest = session?.data.customer;
  let customer = session?.data.customer_id ? all.get(session.data.customer_id) : null;
  const signedIn = !!customer;
  customer ??= guestOf(shop, all, text(body.name || typed.name || guest?.name, 80),
    String(body.phone || typed.phone || guest?.phone || ""), lower(body.email || typed.email || guest?.email));

  const cart = await priced(shop, body, ip, rows, account);
  const payment = ["cod", "prepaid", "upi"].includes(body.payment) ? body.payment : "cod";
  let paid: Row | null = null;
  if (body.razorpay_payment_id) {
    paid = await proven(shop, body, account, cart, payment);
    if (!paid) throw new Refused(400, "We could not verify that payment. Nothing has been charged twice, please try again.");
  }

  const full = "Remove the code to order at the full price.";
  if (body.coupon && cart.coupon_error) throw new Refused(400, `${cart.coupon_error} ${full}`);
  if (!cart.items.length) throw new Refused(400, "Your cart is empty — nothing left in stock for these items.");
  if (cart.min_order && cart.subtotal < cart.min_order) throw new Refused(400, `Minimum order value is ${book.symbol}${Math.round(cart.min_order)}.`);
  const address = {
    line1: text(typed.line1, 120), line2: text(typed.line2, 120), city: text(typed.city, 60), state: text(typed.state, 60),
    pincode: digits(typed.pincode).slice(0, 6), landmark: text(typed.landmark, 80),
  };
  if (!address.line1 || !address.city || !address.pincode) throw new Refused(400, "Address line, city and PIN code are required.");
  const phone = phoneOf(typed.phone || customer.phone);
  if (digits(phone).length < 10) throw new Refused(400, "Enter a valid 10-digit phone number.");
  if (payment === "upi" && !cart.upi_enabled) throw new Refused(400, "This store does not take UPI payments right now.");
  if (payment === "cod" && !cart.cod_enabled) throw new Refused(400, "Cash on delivery is not available for this store.");
  if (payment === "prepaid" && !cart.online_enabled) throw new Refused(400, "This store is not set up to take online payments yet.");
  const owed = due(book, cart.total, payment);
  if (owed.online > 0 && !paid) throw new Refused(400, "That payment did not go through, so the order was not placed.");

  const when = now(shop), name = text(typed.name || customer.name, 80);
  const placed: any = {
    id: random(8), order_no: "", created_at: when, updated_at: when, status: "new", payment,
    payment_status: payment === "upi" ? "to_check" : owed.on_delivery <= 0 && owed.online > 0 ? "paid" : owed.online > 0 ? "part_paid" : "pending",
    paid_online: owed.online, due_on_delivery: owed.on_delivery, payment_ref: paid ? text(body.razorpay_payment_id, 64) : "",
    upi_due: owed.upi ?? 0, customer_id: customer.id, customer_name: name, customer_email: lower(customer.email),
    phone, address, note: text(body.note, 300), items: cart.items, subtotal: cart.subtotal, discount: cart.discount,
    coupon: cart.coupon, shipping: cart.shipping, tax: cart.tax, gst_percent: cart.gst_percent,
    gst_inclusive: cart.gst_inclusive, total: cart.total, currency: cart.currency,
    history: [{ at: when, status: "new", by: "shopper" }],
  };
  customer = { ...customer, address, phone, name };

  // One payment, one order: whoever removes the payment record first has used it.
  if (paid && !(await drop(paid)).length) throw new Refused(400, "That payment was already used for an order.");
  const row = await put(shop, placed, customer, orders(account, rows));
  if (!paid) await sureOf(shop, row, placed, full);        // money already taken: the order stands
  await rest(`shop_records?id=eq.${row.id}`, send("PATCH", { taken_at: null }));

  const view = signedIn ? shown(customer) : { ...shown(customer), created_at: when };
  if (signedIn) return { order: placed, token, customer: view };
  const data = { customer: view, orders: [...(guest ? session!.data.orders : []), placed.id] };
  if (guest) await rest(`shop_records?${at(shop)}&kind=eq.session&key=eq.${session!.key}`, send("PATCH", { data }));
  return { order: placed, token: guest ? token : await begin(shop, data), customer: view };
}

/** Save the order under the next free number. The table refuses a number that is taken. It is
 *  marked as taken by a phone until sureOf() has looked, so no phone collects it before. */
async function put(shop: Shop, placed: any, customer: any, before: any[]): Promise<Row> {
  const used = new Set(before.map((o) => o.order_no)), month = placed.created_at.slice(2, 4) + placed.created_at.slice(5, 7);
  for (let n = before.length + 1, tries = 0; tries < 30; n++) {
    placed.order_no = `ORD-${month}-${String(n).padStart(4, "0")}`;
    if (used.has(placed.order_no)) continue;
    tries++;
    try {
      const [row] = await add(shop, "order", placed.order_no, { order: placed, customer, symbol: shop.book.symbol }, { taken_at: new Date().toISOString() });
      return row;
    } catch (e) {
      if (!(e instanceof Refused && e.status === 409)) throw e;
    }
  }
  throw new Refused(503, "The shop is very busy. Try again in a minute.");
}

/** Look again now that the order is saved: if someone else's got the last piece or used the
 *  code first, theirs stands and this one is undone. */
async function sureOf(shop: Shop, row: Row, placed: any, full: string) {
  const earlier = (await waiting(shop, "order")).filter((other) => other.id < row.id);
  const [fresh, account] = await Promise.all([find(shop.handle), saved(shop, "discount_codes")]);
  const items = placed.items.map((i: any) => ({ product_id: i.product_id, variant_id: i.variant_id, qty: i.qty }));
  const again = price(fresh, items, placed.coupon, account, earlier);
  const short = again.items.length !== placed.items.length || again.items.some((i, n) => i.qty !== placed.items[n].qty);
  if (!short && !again.coupon_error) return;
  await drop(row);
  throw new Refused(400, short ? "Someone just bought the last of these. Check your bag and try again." : `${again.coupon_error} ${full}`);
}

async function cancel(shop: Shop, body: any, _token: string, ip: string) {
  await count(`shop_cancel:${ip}`, 20, 60);
  const id = text(body.order_id, 40), rows = await waiting(shop, "order");
  const found = orders(await saved(shop, "store_orders"), rows).find((o) => o.id === id);
  if (!found) throw new Refused(404, "Order not found");
  if (["delivered", "cancelled"].includes(found.status)) return { ok: false, message: `This order is already ${found.status}.` };
  await addOnce(shop, "cancel", id, { order_id: id, reason_code: text(body.reason_code, 40), reason_text: text(body.reason_text, 300) });
  return { ok: true, message: "We've told the seller. Nothing is cancelled yet — they will message you on WhatsApp shortly." };
}

// ---------------------------------------------------------------- reviews

const publicReview = (r: any) => ({
  id: r.id, name: r.name || "A customer", rating: r.rating, text: r.text ?? "", date: String(r.created_at ?? "").slice(0, 10), verified: true,
});

/** The newest version of every review. One per customer and product. */
function allReviews(account: any, rows: Row[]): any[] {
  const all = new Map((account.store_reviews ?? []).map((r: any) => [`${r.customer_id}/${r.product_id}`, r]));
  for (const { kind, data } of rows) if (kind === "review") all.set(`${data.customer_id}/${data.product_id}`, data);
  return [...all.values()];
}

/** The order in which this shopper bought the product, or undefined. */
const bought = (who: { orders: any[] } | null, product: string) =>
  who?.orders.find((o) => o.status !== "cancelled" && o.items.some((i: any) => i.product_id === product));

async function reviewing(shop: Shop, token: string) {
  const session = await sessionOf(shop, token);
  const rows = await waiting(shop, "review", ...(session ? ["order", "customer"] : []));
  const account = await saved(shop, "store_reviews", ...(session ? ["store_orders", "store_customers"] : []));
  return { all: allReviews(account, rows), who: known(session, account, rows) };
}

function reviewsFor(all: any[], who: any, product: string) {
  const list = all.filter((r) => r.product_id === product && !r.hidden).sort((a, b) => (a.created_at < b.created_at ? 1 : -1));
  const own = who && all.find((r) => r.product_id === product && r.customer_id === who.customer.id);
  return {
    count: list.length, average: list.length ? Math.round(list.reduce((sum, r) => sum + r.rating, 0) / list.length * 10) / 10 : null,
    reviews: list.slice(0, 50).map(publicReview), can_review: !!bought(who, product), mine: own ? publicReview(own) : null,
  };
}

async function reviews(shop: Shop, product: string, token: string) {
  const { all, who } = await reviewing(shop, token);
  return reviewsFor(all, who, product);
}

async function review(shop: Shop, body: any, token: string, ip: string) {
  await count(`shop_review:${ip}`, 20, 60);
  const { all, who } = await reviewing(shop, token);
  if (!who) throw new Refused(401, "Log in to continue.");
  const rating = Math.trunc(Number(body.rating)), words = String(body.text ?? "").split(/\s+/).filter(Boolean).join(" ");
  const product = text(body.product_id, 80), order = bought(who, product);
  if (!(rating >= 1 && rating <= 5)) throw new Refused(400, "Pick 1 to 5 stars.");
  if (words.length < 3) throw new Refused(400, "Write a few words about it.");
  if (words.length > 1000) throw new Refused(400, "Keep it under 1000 characters.");
  if (!order) throw new Refused(400, "Only customers who bought this can review it.");

  const names = String(who.customer.name ?? "").split(/\s+/).filter(Boolean), when = now(shop).slice(0, 19);
  const old = all.find((r) => r.product_id === product && r.customer_id === who.customer.id);
  const next = {
    id: random(6), product_id: product, product_name: order.items.find((i: any) => i.product_id === product).name,
    customer_id: who.customer.id, name: names.length > 1 ? `${names[0]} ${names.at(-1)![0]}.` : names[0] ?? "A customer",
    order_no: order.order_no, created_at: when, hidden: false, ...old, rating, text: words, updated_at: when,
  };
  await add(shop, "review", `${next.id}:${random(4)}`, next);
  return reviewsFor([...all.filter((r) => r !== old), next], who, product);
}

// ---------------------------------------------------------------- campaign links

/** Someone opened a link with a code in it. Unknown codes are ignored: this is a public page. */
async function visit(shop: Shop, body: any, _token: string, ip: string) {
  if (codeOf(body.code)) await clicked(shop, codeOf(body.code), ip);
  return { ok: true };
}

async function clicked(shop: Shop, code: string, ip: string) {
  const { discount_codes } = await saved(shop, "discount_codes");
  if (!Object.hasOwn(discount_codes ?? {}, code)) return;
  try {
    await count(`shop_click:${ip}`, 60, 60);
    await count(`shop_click:${shop.email}:${code}`, 50, 1440);
  } catch (e) {
    if (e instanceof Refused) return;                    // only not counted: the page still works
    throw e;
  }
  await add(shop, "visit", `click:${code}:${random(4)}`, { code, event: "click", at: now(shop).slice(0, 19) });
}

/** /w/<token>/<code>: a WhatsApp chat with a seller who has no shop, their code already typed. */
async function chatLink(token: string, raw: string, ip: string) {
  const [row] = /^\w{6,20}$/.test(token) ? await rest(`shop_records?kind=eq.chat&key=eq.${token}&select=email,data&order=id.asc&limit=1`) : [];
  if (!row) throw new Refused(404, "This link is not valid.");
  const code = codeOf(raw), { number, brand } = row.data;
  await clicked({ email: row.email, handle: "", book: {} }, code, ip);
  return { code, url: `https://wa.me/${number}?text=${encodeURIComponent(`Hi${brand ? ` ${brand}` : ""}! I'd like to use my code ${code}`)}` };
}
