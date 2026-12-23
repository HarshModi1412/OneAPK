// Supabase Edge Function "phone": the Android app's only way into the database.
//
// The app cannot carry the database's secret key: anyone can unpack an app and read
// it. That key stays here. The app sends an email and password, gets a sign-in token,
// and from then on this function only ever touches rows that belong to that account.
//
// Turn "Verify JWT" OFF for this function. It checks its own sign-in tokens.
// Optional secret: CS_SECRET_KEY, the same value the website used, if it had one.
// Without it, sales data the website saved cannot be opened.

const BASE = Deno.env.get("SUPABASE_URL") ?? "";
const KEY = adminKey();
const BUCKET = Deno.env.get("DATA_BUCKET") || "user-datasets";
const SESSION_DAYS = 30;
const HASH_ROUNDS = 600_000;
const MAX_BODY = 40 * 1024 * 1024;

// What an account may do with its own rows: s = read, i = add, u = change, d = delete.
const TABLES: Record<string, string> = {
  users: "s", user_state: "siud", usage_logs: "si", purchases: "su", feedback: "sid",
  inventory: "siud", product_inventory_map: "siud", inventory_waste: "siud",
  purchase_orders: "siud", products: "siud", product_aliases: "siud", sites: "siud", media: "siud",
};

class Refused extends Error {
  status: number;
  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

Deno.serve(async (req: Request) => {
  try {
    if (req.method !== "POST") throw new Refused(405, "Open the One Tap Manager app instead.");
    if (Number(req.headers.get("content-length") ?? 0) > MAX_BODY) throw new Refused(413, "That file is too big.");
    const op = new URL(req.url).searchParams.get("op") ?? "";
    if (op === "login") return json(await login(await req.json(), caller(req)));
    if (op === "register") return json(await register(await req.json(), caller(req)));

    const token = req.headers.get("x-otm-token") ?? "";
    const me = await whoIs(token);
    if (op === "open") return new Response(await open(new Uint8Array(await req.arrayBuffer())));
    if (op === "key") return json({ key: await ownKey(me) });
    if (op === "rows") return json(await rows(me, await req.json()));
    if (op === "file") return json(await file(me, await req.json()));
    if (op === "logout") {
      await rest(`sessions?token_hash=eq.${await sha256(token)}`, { method: "DELETE" });
      return json({ ok: true });
    }
    if (op === "delete_account") {
      const own = `email=eq.${encodeURIComponent(me)}`;
      const pictures = (await rest(`media?${own}&select=id`)).map((row: any) => `media/${row.id}`);
      if (pictures.length) await storage(`object/${BUCKET}`, send("DELETE", { prefixes: pictures }));
      for (const table of ["media", "sessions", "usage_logs", "users"]) await rest(`${table}?${own}`, { method: "DELETE" });
      return json({ ok: true });
    }
    throw new Refused(404, "Unknown request.");
  } catch (e) {
    if (e instanceof Refused) return json({ error: e.message }, e.status);
    console.error(e);
    return json({ error: "The database could not answer. Try again in a minute." }, 502);
  }
});

// ------------------------------------------------------------------ signing in

async function login(body: any, ip: string) {
  const email = clean(body.email), password = String(body.password ?? "").trim();
  await limit(`login_fail:${email}`, 15, 15);
  await limit(`login_fail:${ip}`, 60, 15);
  const [user] = await rest(`users?email=eq.${encodeURIComponent(email)}&select=email,password_hash`);
  // A made-up hash when there is no such account, so both answers take as long.
  const stored = user?.password_hash ?? `pbkdf2$${HASH_ROUNDS}$${"00".repeat(16)}$${"00".repeat(32)}`;
  if (!(await matches(password, stored)) || !user) {
    await note(`login_fail:${email}`);
    await note(`login_fail:${ip}`);
    throw new Refused(401, "Invalid credentials");
  }
  if (rounds(stored) < HASH_ROUNDS) {
    await rest(`users?email=eq.${encodeURIComponent(email)}`, send("PATCH", { password_hash: await hash(password) }));
  }
  const token = base64url(crypto.getRandomValues(new Uint8Array(32)));
  const expires_at = new Date(Date.now() + SESSION_DAYS * 86_400_000).toISOString();
  await rest("sessions", send("POST", { token_hash: await sha256(token), email, expires_at }));
  return { token, email };
}

async function register(body: any, ip: string) {
  const email = clean(body.email), password = String(body.password ?? "").trim();
  if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email)) throw new Refused(400, "Please enter a valid email address");
  if (password.length < 6) throw new Refused(400, "Password must be at least 6 characters");
  await limit(`register:${ip}`, 10, 60);
  const [taken] = await rest(`users?email=eq.${encodeURIComponent(email)}&select=email`);
  if (taken) throw new Refused(400, "An account with this email already exists. Just log in from the app.");
  await note(`register:${ip}`);
  // The plan is never taken from the app: everyone starts on the trial.
  await rest("users", send("POST", { email, password_hash: await hash(password), plan: "free" }));
  return { ok: true };
}

async function whoIs(token: string): Promise<string> {
  if (token) {
    const [row] = await rest(`sessions?token_hash=eq.${await sha256(token)}&select=email,expires_at`);
    if (row && (!row.expires_at || new Date(row.expires_at).getTime() > Date.now())) return row.email;
  }
  throw new Refused(401, "Please sign in again.");
}

/** Refuse when `what` was noted `most` times in the last `minutes`. */
async function limit(what: string, most: number, minutes: number) {
  const since = new Date(Date.now() - minutes * 60_000).toISOString();
  const seen = await rest(`usage_logs?email=eq.${encodeURIComponent(what)}&feature=eq.phone_guard` +
    `&ts=gte.${encodeURIComponent(since)}&select=id&limit=${most}`);
  if (seen.length >= most) throw new Refused(429, `Too many tries. Wait ${minutes} minutes and try again.`);
}

const note = (what: string) => rest("usage_logs", send("POST", { email: what, feature: "phone_guard" }));

// ---------------------------------------------------------- the account's own rows

async function rows(me: string, q: any) {
  const { table, action } = q;
  const allowed = Object.hasOwn(TABLES, table) ? TABLES[table] : "";
  const need = ({ select: "s", insert: "i", update: "u", upsert: "iu", delete: "d" } as Record<string, string>)[action];
  if (!need || [...need].some((n) => !allowed.includes(n))) throw new Refused(403, "Not allowed from the app.");

  const own = `email=eq.${encodeURIComponent(me)}`;
  const where = [own, ...(q.where ?? []).map(filter)].join("&");

  if (action === "select") {
    let path = `${table}?${where}&select=*`;
    if (q.order) path += `&order=${column(q.order)}.${q.desc ? "desc" : "asc"}`;
    if (q.limit) path += `&limit=${Number(q.limit)}`;
    const data = await rest(path);
    for (const row of data) delete row.password_hash;
    if (table === "sites" && !data.length) return { data: await taken(q.where ?? []) };
    return { data };
  }
  if (action === "delete") return { data: await rest(`${table}?${where}`, send("DELETE")) };

  // The web app also keeps a list of its own under a made-up account. Saving that as the
  // seller's row would replace everything the seller has.
  if (q.row?.email && clean(q.row.email) !== me) throw new Refused(403, "Not allowed from the app.");

  const row = { ...q.row, email: me };
  if (action === "insert") return { data: await rest(table, send("POST", row)) };
  if (action === "update") {
    if (table !== "purchases") return { data: await rest(`${table}?${where}`, send("PATCH", row)) };
    // Credits can only be spent from the app, never handed back or added.
    const used = Number(row.credits_used);
    return { data: await rest(`purchases?${where}&credits_used=lt.${used}`, send("PATCH", { credits_used: used })) };
  }
  // Upsert. Changing only our own row first means nobody can take over a row by its id.
  const id = q.on_conflict || (row.id === undefined ? "email" : "id");
  const mine = id === "email" ? own : `${own}&${filter([id, "eq", row[id]])}`;
  const changed = await rest(`${table}?${mine}`, send("PATCH", row));
  return { data: changed.length ? changed : await rest(table, send("POST", row)) };
}

/** Whether another shop has this web address, without saying whose it is. */
async function taken(where: any[]) {
  const handle = where.find(([name, how]) => name === "handle" && how === "eq")?.[2];
  if (handle === undefined) return [];
  const found = await rest(`sites?handle=eq.${encodeURIComponent(handle)}&select=handle&limit=1`);
  return found.map((row: any) => ({ handle: row.handle, email: "another-seller" }));
}

function column(name: string): string {
  if (!/^[a-z_]+(->>[a-z_]+)?$/.test(name)) throw new Refused(400, "Bad column.");
  return encodeURIComponent(name);
}

function filter([name, how, value]: [string, string, unknown]): string {
  if (how !== "eq" && how !== "gte") throw new Refused(400, "Bad filter.");
  return `${column(name)}=${how}.${encodeURIComponent(String(value))}`;
}

// ------------------------------------------------------------------------- files

/** Short-lived links, so pictures and videos go straight to storage and back. */
async function file(me: string, q: any) {
  const path = String(q.path ?? "");
  const folder = (await sha256(me)).slice(0, 32) + "/";
  const media = /^media\/([\w.-]+)$/.exec(path)?.[1];
  if (!media && !new RegExp(`^${folder}[\\w.-]+$`).test(path)) throw new Refused(403, "Not allowed from the app.");

  if (q.action === "get") {
    const link = await storage(`object/sign/${BUCKET}/${path}`, send("POST", { expiresIn: 300 }), [400, 404]);
    return { url: link && `${BASE}/storage/v1${link.signedURL}` };
  }
  if (media) {
    const [row] = await rest(`media?id=eq.${encodeURIComponent(media)}&select=email`);
    if (row ? row.email !== me : q.action === "remove") throw new Refused(403, "Not allowed from the app.");
  }
  if (q.action === "remove") {
    await storage(`object/${BUCKET}`, send("DELETE", { prefixes: [path] }));
    return { ok: true };
  }
  if (q.action !== "put") throw new Refused(400, "Unknown request.");
  const options = send("POST", {});
  options.headers = { ...options.headers, "x-upsert": "true" };
  const link = await storage(`object/upload/sign/${BUCKET}/${path}`, options);
  return { url: `${BASE}/storage/v1${link.url}` };
}

// -------------------------------------------------------------------- encryption

/** Opens data the website encrypted with its one key. The key itself never leaves. */
async function open(sealed: Uint8Array): Promise<Uint8Array> {
  const saved = await rest("app_config?key=eq.fernet_key&select=value");
  const keys = [Deno.env.get("CS_SECRET_KEY"), saved[0]?.value].filter(Boolean) as string[];
  const text = new TextDecoder().decode(sealed).trim();
  let raw: Uint8Array;
  try { raw = bytes(text); } catch { throw new Refused(422, "Not encrypted data."); }
  if (raw.length < 73 || raw[0] !== 0x80) throw new Refused(422, "Not encrypted data.");
  for (const key of keys) {
    const both = bytes(key.trim());
    const check = await crypto.subtle.importKey("raw", both.slice(0, 16), { name: "HMAC", hash: "SHA-256" }, false, ["verify"]);
    if (!(await crypto.subtle.verify("HMAC", check, raw.slice(-32), raw.slice(0, -32)))) continue;
    const secret = await crypto.subtle.importKey("raw", both.slice(16), "AES-CBC", false, ["decrypt"]);
    return new Uint8Array(await crypto.subtle.decrypt({ name: "AES-CBC", iv: raw.slice(9, 25) }, secret, raw.slice(25, -32)));
  }
  throw new Refused(422, "This was saved with a different key.");
}

/** A key only this account gets. The app encrypts what it saves with it. */
async function ownKey(me: string): Promise<string> {
  const read = () => rest("app_config?key=eq.phone_key&select=value");
  let [row] = await read();
  if (!row) {
    const value = base64url(crypto.getRandomValues(new Uint8Array(32)));
    await rest("app_config?on_conflict=key", {
      ...send("POST", { key: "phone_key", value }),
      headers: { "content-type": "application/json", prefer: "resolution=ignore-duplicates" },
    });
    [row] = await read();
  }
  const root = await crypto.subtle.importKey("raw", bytes(row.value), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return base64url(new Uint8Array(await crypto.subtle.sign("HMAC", root, new TextEncoder().encode(me))));
}

// ---------------------------------------------------------------------- passwords
// The same format as backend/core/auth.py: pbkdf2$rounds$salt$hash

function parts(stored: string): [number, string, string] | null {
  const bits = stored.startsWith("pbkdf2$") ? stored.slice(7).split("$") : [];
  if (bits.length === 3) return [Number(bits[0]), bits[1], bits[2]];
  if (bits.length === 2) return [OLD_ROUNDS, bits[0], bits[1]];
  return null;
}

const OLD_ROUNDS = 100_000;
const rounds = (stored: string) => parts(stored)?.[0] ?? 0;

async function derive(password: string, salt: string, count: number): Promise<string> {
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(password), "PBKDF2", false, ["deriveBits"]);
  const salted = Uint8Array.from(salt.match(/../g) ?? [], (h) => parseInt(h, 16));
  return hex(await crypto.subtle.deriveBits({ name: "PBKDF2", hash: "SHA-256", salt: salted, iterations: count }, key, 256));
}

async function hash(password: string): Promise<string> {
  const salt = hex(crypto.getRandomValues(new Uint8Array(16)).buffer);
  return `pbkdf2$${HASH_ROUNDS}$${salt}$${await derive(password, salt, HASH_ROUNDS)}`;
}

async function matches(password: string, stored: string): Promise<boolean> {
  const p = parts(stored);
  // Very old rows held the password itself. Compared as hashes, so timing says nothing.
  const [a, b] = p ? [await derive(password, p[1], p[0]), p[2]] : [await sha256(password), await sha256(stored)];
  let different = a.length ^ b.length;
  for (let i = 0; i < a.length; i++) different |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return different === 0;
}

// ------------------------------------------------------------------------ helpers

function adminKey(): string {
  try {
    const key = JSON.parse(Deno.env.get("SUPABASE_SECRET_KEYS") ?? "{}").default;
    if (key) return key;
  } catch { /* an older project has only the key below */ }
  return Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
}

async function call(path: string, init: any, fine: number[]) {
  const headers: Record<string, string> = { apikey: KEY, ...init.headers };
  if (KEY.startsWith("ey")) headers.authorization = `Bearer ${KEY}`;
  const res = await fetch(`${BASE}/${path}`, { ...init, headers });
  const text = await res.text();
  if (fine.includes(res.status)) return null;
  if (res.status === 409) throw new Refused(409, "That is already taken.");
  if (!res.ok) throw new Error(`${init.method ?? "GET"} ${path.split("?")[0]} ${res.status} ${text.slice(0, 300)}`);
  return text ? JSON.parse(text) : [];
}

const rest = (path: string, init: any = {}) => call(`rest/v1/${path}`, init, []);
const storage = (path: string, init: any, fine: number[] = []) => call(`storage/v1/${path}`, init, fine);

const send = (method: string, body?: unknown): any => ({
  method, body: body === undefined ? undefined : JSON.stringify(body),
  headers: { "content-type": "application/json", prefer: "return=representation" },
});

const json = (body: unknown, status = 200) => Response.json(body, { status });
const clean = (email: unknown) => String(email ?? "").trim().toLowerCase();
const caller = (req: Request) => (req.headers.get("x-forwarded-for") ?? "").split(",")[0].trim() || "unknown";
const hex = (b: ArrayBuffer) => [...new Uint8Array(b)].map((x) => x.toString(16).padStart(2, "0")).join("");
const sha256 = async (s: string) => hex(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)));
const base64url = (b: Uint8Array) => btoa(String.fromCharCode(...b)).replaceAll("+", "-").replaceAll("/", "_");

function bytes(text: string): Uint8Array {
  const raw = atob(text.replaceAll("-", "+").replaceAll("_", "/"));
  const out = new Uint8Array(raw.length);
  for (let i = 0; i < raw.length; i++) out[i] = raw.charCodeAt(i);
  return out;
}
