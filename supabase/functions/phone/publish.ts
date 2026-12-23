// The seller's side of their shop on the internet. Called by phone_shop.py with the seller's
// sign-in, so everything here is about the account `me` and nobody else's.
//
// The shop's pages are drawn by the phone and kept in the public bucket "shops", where the
// Cloudflare site (shop-site/) reads them:
//   shops/<shop address>/index.html, p/<product id>.html, legal/*.html, site.json, ...
//   shops/pictures/<file>   the shop's pictures, copied from the private bucket
//   shops/shared/<file>     pictures sent in campaigns

import { BASE, Refused, rest, send, sha256, storage } from "./common.ts";

const PRIVATE = Deno.env.get("DATA_BUCKET") || "user-datasets";
const PUBLIC = "shops";
const MOST_PAGES = 1100;
const MOST_PICTURES = 5000;
const COPIES_PER_CALL = 60;          // a call may not run for minutes; the phone asks again
const BIGGEST_PAGE = 6 * 1024 * 1024;

const PAGE = /^(index\.html|site\.json|legal\.json|sitemap\.xml|p\/\w{1,80}\.html|legal\/(privacy|terms|refunds)\.html)$/;
const PICTURE = /^\w[\w.-]{0,120}$/;
const KINDS: Record<string, string> = { html: "text/html", json: "application/json", xml: "application/xml" };

/** What shoppers did that a phone collects. The other kinds stay here. */
const FOR_PHONE = "kind=in.(order,customer,review,visit,cancel)";

const mine = (me: string) => `email=eq.${encodeURIComponent(me)}`;

export const OWNER: Record<string, (me: string, body: any) => Promise<unknown>> = {
  shop_publish: publish,
  shop_remove: async (me) => (await forget(me), { ok: true }),
  shop_inbox: inbox,
  shop_done: done,
  shop_waiting: waiting,
  shop_chat: chat,
  shop_picture: picture,
};

// ------------------------------------------------------------------- publishing

/** Take the shop's pages. `all` says what the shop is made of (path -> sha256) and `files`
 *  holds the text of some of them. Answers which ones are still needed, so the phone sends
 *  only what changed and calls again until nothing is. */
async function publish(me: string, body: any) {
  const all = body.all ?? {}, files = body.files ?? {}, wanted: string[] = body.pictures ?? [];
  const paths = Object.keys(all);
  if (!paths.includes("index.html") || paths.length > MOST_PAGES || wanted.length > MOST_PICTURES ||
    !paths.every((path) => PAGE.test(path)) || !wanted.every((name) => PICTURE.test(name))) {
    throw new Refused(400, "This shop could not be published.");
  }
  const [site] = await rest(`sites?${mine(me)}&select=handle,published`);
  const handle = String(site?.handle ?? "");
  if (!site?.published || handle !== body.handle || !/^[a-z0-9-]{3,40}$/.test(handle)) {
    throw new Refused(409, "Publish the shop first.");
  }

  const [own, others] = await Promise.all([
    rest(`shop_records?${mine(me)}&kind=eq.site&select=id,key,data`),
    rest(`shop_records?kind=eq.site&key=eq.${handle}&email=neq.${encodeURIComponent(me)}&select=id,key,data`),
  ]);
  // The seller's previous address, and whoever had this address before giving it up.
  for (const old of [...own.filter((row: any) => row.key !== handle), ...others]) await takeDown(old);

  const now = own.find((row: any) => row.key === handle)?.data ?? {};
  const have: Record<string, string> = now.files ?? {};
  const pictures = new Set<string>(now.pictures ?? []);

  // A picture that is not theirs, or no longer exists, is left out instead of asked for forever.
  const skipped = new Set<string>(now.skipped ?? []);
  const missing = wanted.filter((name) => !pictures.has(name) && !skipped.has(name)).slice(0, COPIES_PER_CALL);
  const copied = await copy(me, missing, "pictures");
  for (const name of missing) (copied.includes(name) ? pictures : skipped).add(name);

  await each(8, Object.entries(files), async ([path, text]) => {
    if (typeof text !== "string" || text.length > BIGGEST_PAGE || await sha256(text) !== all[path]) {
      throw new Refused(400, "This shop could not be published.");
    }
    await put(`${handle}/${path}`, text, KINDS[path.split(".").pop()!]);
    have[path] = all[path];
  });

  const need = paths.filter((path) => have[path] !== all[path]);
  const more = wanted.some((name) => !pictures.has(name) && !skipped.has(name));
  if (!need.length && !more) {
    const gone = Object.keys(have).filter((path) => !(path in all));
    const used = new Set(wanted), unused = [...pictures].filter((name) => !used.has(name));
    await erase([...gone.map((path) => `${handle}/${path}`), ...unused.map((name) => `pictures/${name}`)]);
    for (const path of gone) delete have[path];
    for (const name of unused) pictures.delete(name);
  }
  await save(me, "site", handle, {
    files: have, pictures: [...pictures], skipped: need.length || more ? [...skipped] : [], book: body.book ?? now.book ?? {},
  });
  return { need, more, address: await address() };
}

/** Everything this account has in public: gone. Orders still waiting are kept. */
export async function forget(me: string) {
  for (const row of await rest(`shop_records?${mine(me)}&kind=eq.site&select=id,key,data`)) await takeDown(row);
}

async function takeDown(row: any) {
  const { files = {}, pictures = [] } = row.data;
  await erase([
    ...Object.keys(files).map((path) => `${row.key}/${path}`),
    ...pictures.map((name: string) => `pictures/${name}`),
  ]);
  await rest(`shop_records?id=eq.${row.id}`, { method: "DELETE" });
}

const put = (path: string, body: string, kind: string) =>
  storage(`object/${PUBLIC}/${path}`, {
    method: "POST", body,
    headers: { "content-type": `${kind}; charset=utf-8`, "cache-control": "max-age=30", "x-upsert": "true" },
  });

export async function erase(paths: string[]) {
  for (let i = 0; i < paths.length; i += 500) {
    await storage(`object/${PUBLIC}`, send("DELETE", { prefixes: paths.slice(i, i + 500) }));
  }
}

/** Copy this account's own pictures to where the public can see them. Answers which it copied. */
async function copy(me: string, names: string[], folder: string): Promise<string[]> {
  if (!names.length) return [];
  const list = names.map((name) => `"${name}"`).join(",");
  const owned = await rest(`media?${mine(me)}&id=in.(${encodeURIComponent(list)})&select=id`);
  const out: string[] = [];
  await each(8, owned, async ({ id }: any) => {
    const options = send("POST", {
      bucketId: PRIVATE, sourceKey: `media/${id}`, destinationBucket: PUBLIC, destinationKey: `${folder}/${id}`,
    });
    options.headers["x-upsert"] = "true";
    if (await storage("object/copy", options, [400, 404])) out.push(id);
  });
  return out;
}

/** Runs `work` for every item, `size` at a time. */
async function each<T>(size: number, items: T[], work: (item: T) => Promise<unknown>) {
  for (let i = 0; i < items.length; i += size) await Promise.all(items.slice(i, i + size).map(work));
}

/** Add this account's record, or replace what it holds. */
async function save(me: string, kind: string, key: string, data: unknown) {
  const where = `shop_records?${mine(me)}&kind=eq.${kind}&key=eq.${encodeURIComponent(key)}`;
  const changed = await rest(where, send("PATCH", { data }));
  if (!changed.length) await rest("shop_records", send("POST", { email: me, kind, key, data }));
}

/** Where shops are on the internet, such as "https://shops.example.workers.dev". Empty until it is set. */
async function address(): Promise<string> {
  const [row] = await rest("app_config?key=eq.shop_address&select=value");
  return String(row?.value ?? "").replace(/\/+$/, "");
}

// ------------------------------------------------------------- what shoppers did

/** Hand over what is waiting, oldest first. Marked as taken by this phone, so a second one on
 *  the same account does not count an order twice. A phone that lost its signal gets the same
 *  again; if it never comes back, others get it after 2 minutes. */
async function inbox(me: string, body: any) {
  const late = encodeURIComponent(new Date(Date.now() - 120_000).toISOString());
  const phone = String(body.phone ?? "");
  if (!/^\w{8,40}$/.test(phone)) throw new Refused(400, "Update the app to receive orders.");
  const [at, rows] = await Promise.all([
    address(),
    rest(`shop_records?${mine(me)}&${FOR_PHONE}&or=(taken_at.is.null,taken_at.lt.${late},taken_by.eq.${phone})`,
      send("PATCH", { taken_at: new Date().toISOString(), taken_by: phone })),
  ]);
  rows.sort((a: any, b: any) => a.id - b.id);
  return { address: at, rows: rows.map(({ id, kind, data }: any) => ({ id, kind, data })) };
}

async function done(me: string, body: any) {
  const ids = (body.ids ?? []).map(Number).filter(Number.isInteger).slice(0, 500);
  if (ids.length) await rest(`shop_records?${mine(me)}&${FOR_PHONE}&id=in.(${ids})`, { method: "DELETE" });
  return { ok: true };
}

/** For the "New order" notification while the app is closed. Takes nothing. */
async function waiting(me: string) {
  const rows = await rest(`shop_records?${mine(me)}&kind=eq.order&select=key,data&order=id.desc&limit=20`);
  return {
    orders: rows.map(({ key, data }: any) => ({
      no: key, name: data.order.customer_name, total: data.order.total, symbol: data.symbol ?? "",
    })),
  };
}

// ------------------------------------------------------- links in campaign messages

/** The WhatsApp chat behind /w/<token>/<code>, for a seller without a shop. */
async function chat(me: string, body: any) {
  const token = String(body.token ?? ""), number = String(body.number ?? "").replace(/\D/g, "");
  if (!/^\w{6,20}$/.test(token) || number.length < 8) throw new Refused(400, "That link could not be made.");
  await save(me, "chat", token, { number, brand: String(body.brand ?? "").slice(0, 80) });
  return { ok: true };
}

/** A web address for one of the seller's pictures, for messages that carry one. */
async function picture(me: string, body: any) {
  const name = String(body.name ?? "");
  const [ok] = PICTURE.test(name) ? await copy(me, [name], "shared") : [];
  return { url: ok ? `${BASE}/storage/v1/object/public/${PUBLIC}/shared/${ok}` : "" };
}
