// Supabase Edge Function "phone": the Android app's only way into the database.
//
// The app cannot carry the database's secret key: anyone can unpack an app and read
// it. That key stays here. The app sends an email and password, gets a sign-in token,
// and from then on this function only ever touches rows that belong to that account.
//
// index.ts    signing in, and the account's own rows and files
// publish.ts  the seller's side of their shop: sending its pages, collecting its orders
// shop.ts     the public side, for shoppers: /phone/shop/<shop>/<action>
// common.ts   what they share
//
// Turn "Verify JWT" OFF for this function. It checks its own sign-in tokens.
// Optional secret: CS_SECRET_KEY, the same value the website used, if it had one.
// Without it, sales data the website saved cannot be opened.

import {
  BASE, base64url, caller, clean, hash, HASH_ROUNDS, json, limit, matches, note, open, ownKey, Refused, rest,
  rounds, send, sha256, storage,
} from "./common.ts";
import { erase, forget, OWNER } from "./publish.ts";
import { shop } from "./shop.ts";

const BUCKET = Deno.env.get("DATA_BUCKET") || "user-datasets";
const SESSION_DAYS = 30;
const MAX_BODY = 40 * 1024 * 1024;

// What an account may do with its own rows: s = read, i = add, u = change, d = delete.
const TABLES: Record<string, string> = {
  users: "s", user_state: "siud", usage_logs: "si", purchases: "su", feedback: "sid",
  inventory: "siud", product_inventory_map: "siud", inventory_waste: "siud",
  purchase_orders: "siud", products: "siud", product_aliases: "siud", sites: "siud", media: "siud",
};

Deno.serve(async (req: Request) => {
  const url = new URL(req.url), shoppers = url.pathname.split("/phone/shop/")[1];
  if (shoppers) return shop(req, shoppers);
  try {
    if (req.method !== "POST") throw new Refused(405, "Open the One Tap Manager app instead.");
    if (Number(req.headers.get("content-length") ?? 0) > MAX_BODY) throw new Refused(413, "That file is too big.");
    const op = url.searchParams.get("op") ?? "";
    if (op === "login") return json(await login(await req.json(), caller(req)));
    if (op === "register") return json(await register(await req.json(), caller(req)));

    const token = req.headers.get("x-otm-token") ?? "";
    const me = await whoIs(token);
    if (op === "open") return new Response(await open(new Uint8Array(await req.arrayBuffer())));
    if (op === "key") return json({ key: await ownKey(me) });
    if (op === "rows") return json(await rows(me, await req.json()));
    if (op === "file") return json(await file(me, await req.json()));
    if (Object.hasOwn(OWNER, op)) return json(await OWNER[op](me, await req.json()));
    if (op === "logout") {
      await rest(`sessions?token_hash=eq.${await sha256(token)}`, { method: "DELETE" });
      return json({ ok: true });
    }
    if (op === "delete_account") {
      const own = `email=eq.${encodeURIComponent(me)}`;
      await forget(me);
      const pictures = (await rest(`media?${own}&select=id`)).map((row: any) => row.id);
      if (pictures.length) await storage(`object/${BUCKET}`, send("DELETE", { prefixes: pictures.map((id: string) => `media/${id}`) }));
      await erase(pictures.map((id: string) => `shared/${id}`));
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
