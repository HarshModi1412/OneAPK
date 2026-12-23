// What both sides of the "phone" function use: the seller's app (index.ts, publish.ts) and
// the public shops (shop.ts).

export const BASE = Deno.env.get("SUPABASE_URL") ?? "";
const KEY = adminKey();
export const HASH_ROUNDS = 600_000;

export class Refused extends Error {
  status: number;
  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

/** Refuse when `what` was noted `most` times in the last `minutes`. */
export async function limit(what: string, most: number, minutes: number) {
  const since = new Date(Date.now() - minutes * 60_000).toISOString();
  const seen = await rest(`usage_logs?email=eq.${encodeURIComponent(what)}&feature=eq.phone_guard` +
    `&ts=gte.${encodeURIComponent(since)}&select=id&limit=${most}`);
  if (seen.length >= most) throw new Refused(429, `Too many tries. Wait ${minutes} minutes and try again.`);
}

export async function note(what: string) {
  await rest("usage_logs", send("POST", { email: what, feature: "phone_guard" }));
  if (Math.random() < 0.02) {        // these only matter for a day: clear old ones now and then
    const old = encodeURIComponent(new Date(Date.now() - 2 * 86_400_000).toISOString());
    await rest(`usage_logs?feature=eq.phone_guard&ts=lt.${old}`, { method: "DELETE" });
  }
}

/** Refuse too many of the same thing, and count this one. */
export async function count(what: string, most: number, minutes: number) {
  await limit(what, most, minutes);
  await note(what);
}

// -------------------------------------------------------------------- encryption

/** Opens data the website encrypted with its one key, or an account's phone encrypted with
 *  `own`. The keys themselves never leave. */
export async function open(sealed: Uint8Array, own = ""): Promise<Uint8Array> {
  const saved = await rest("app_config?key=eq.fernet_key&select=value");
  const keys = [own, Deno.env.get("CS_SECRET_KEY"), saved[0]?.value].filter(Boolean) as string[];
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
export async function ownKey(me: string): Promise<string> {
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
export const rounds = (stored: string) => parts(stored)?.[0] ?? 0;

async function derive(password: string, salt: string, count: number): Promise<string> {
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(password), "PBKDF2", false, ["deriveBits"]);
  const salted = Uint8Array.from(salt.match(/../g) ?? [], (h) => parseInt(h, 16));
  return hex(await crypto.subtle.deriveBits({ name: "PBKDF2", hash: "SHA-256", salt: salted, iterations: count }, key, 256));
}

export async function hash(password: string): Promise<string> {
  const salt = hex(crypto.getRandomValues(new Uint8Array(16)).buffer);
  return `pbkdf2$${HASH_ROUNDS}$${salt}$${await derive(password, salt, HASH_ROUNDS)}`;
}

export async function matches(password: string, stored: string): Promise<boolean> {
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

export const rest = (path: string, init: any = {}) => call(`rest/v1/${path}`, init, []);
export const storage = (path: string, init: any, fine: number[] = []) => call(`storage/v1/${path}`, init, fine);

export const send = (method: string, body?: unknown): any => ({
  method, body: body === undefined ? undefined : JSON.stringify(body),
  headers: { "content-type": "application/json", prefer: "return=representation" },
});

export const json = (body: unknown, status = 200) => Response.json(body, { status });
export const clean = (email: unknown) => String(email ?? "").trim().toLowerCase();
export const caller = (req: Request) => (req.headers.get("x-forwarded-for") ?? "").split(",")[0].trim() || "unknown";
export const hex = (b: ArrayBuffer) => [...new Uint8Array(b)].map((x) => x.toString(16).padStart(2, "0")).join("");
export const sha256 = async (s: string) => hex(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)));
export const base64url = (b: Uint8Array) => btoa(String.fromCharCode(...b)).replaceAll("+", "-").replaceAll("/", "_");

export function bytes(text: string): Uint8Array {
  const raw = atob(text.replaceAll("-", "+").replaceAll("_", "/"));
  const out = new Uint8Array(raw.length);
  for (let i = 0; i < raw.length; i++) out[i] = raw.charCodeAt(i);
  return out;
}
