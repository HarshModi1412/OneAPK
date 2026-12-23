// Sellers' shops on the internet: https://<this site>/<shop>
//
// Each shop's pages are drawn by the seller's app and stored in Supabase (publish.ts there).
// This passes them on, along with the shop's pictures, and hands what shoppers do (carts,
// orders, sign-ins) to the Supabase function "phone" (shop.ts there). It holds no secrets.
//
// Scripts and styles in public/ are served by Cloudflare before this code runs.

const PAGE_FRESH = 30;               // seconds a page may be old after a seller changes the shop
const PICTURE = /^\/generated_images\/(\w[\w.-]{0,120})$/;
const SHOP = /^\/(?:s\/)?([a-z0-9-]{3,40})(?:\/(.*))?$/;
const ACTION = /^\/api\/shop\/([\w-]{3,40})\/([a-z-]{2,20})$/;
const MOST_SENT = 64 * 1024;

// Every shop shares this web address, so a page may only run the scripts below. Otherwise a
// dishonest seller could put a script in their shop that reads other shops' sign-ins.
const POLICY = [
  "default-src 'none'",
  "script-src 'self' https://checkout.razorpay.com",
  "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com",
  "font-src https://fonts.gstatic.com",
  "img-src 'self' https: data:",
  "media-src 'self' https:",
  "connect-src 'self' https://*.razorpay.com",
  "frame-src https://*.razorpay.com",
  "form-action 'self'",
  "base-uri 'none'",
  "frame-ancestors 'none'",
].join("; ");

export default {
  async fetch(req, env) {
    try {
      return await answer(req, env, new URL(req.url));
    } catch (e) {
      console.error(e);
      return new URL(req.url).pathname.startsWith("/api/")
        ? json({ detail: "The shop could not answer. Try again in a minute." }, 502)
        : page("This shop could not be opened", "Try again in a minute.", 502);
    }
  },
};

async function answer(req, env, url) {
  const reading = req.method === "GET" || req.method === "HEAD";
  const action = ACTION.exec(url.pathname);
  if (action) return shopAction(req, env, url, action[1].toLowerCase(), action[2], reading);
  if (url.pathname === "/api/legal/config") return json({});            // no analytics on shops
  if (url.pathname === "/api/client-error" && req.method === "POST") {
    console.error("page error", (await req.text()).slice(0, 2000));
    return new Response(null, { status: 204 });
  }
  if (!reading) return json({ detail: "Not Found" }, 404);

  const picture = PICTURE.exec(url.pathname);
  if (picture) return showPicture(req, env, picture[1]);
  const link = /^\/w\/(\w{6,20})\/([\w-]{1,40})$/.exec(url.pathname);
  if (link) return chatLink(req, env, link[1], link[2]);
  if (url.pathname === "/") return page("One Tap Manager shops", "Open the link the shop gave you to visit it.");

  const shop = SHOP.exec(url.pathname.toLowerCase().replace(/\/+$/, ""));
  return (shop && await showPage(env, shop[1], shop[2] ?? "")) ||
    page("There is no shop here", "Check the link, or ask the shop to send it again.", 404);
}

// ------------------------------------------------------------------------ pages

const stored = (env, path, options) => fetch(`${env.SUPABASE}/storage/v1/object/public/shops/${path}`, options);
const fresh = { cf: { cacheEverything: true, cacheTtl: PAGE_FRESH } };

async function showPage(env, shop, path) {
  let file = "index.html", kind = "text/html";
  if (path.startsWith("p/")) file = `p/${/^p\/(?:.*-)?(\w{1,80})$/.exec(path)?.[1]}.html`;
  else if (/^legal\/(privacy|terms|refunds)$/.test(path)) file = `${path}.html`;
  else if (path === "sitemap.xml") [file, kind] = [path, "application/xml"];
  else if (path) return null;

  let found = await stored(env, `${shop}/${file}`, fresh);
  // A product that is no longer sold: the shop itself is better than nothing.
  if (!found.ok && path.startsWith("p/")) found = await stored(env, `${shop}/index.html`, fresh);
  if (!found.ok) return null;
  return new Response(found.body, { headers: {
    "content-type": `${kind}; charset=utf-8`, "cache-control": "no-cache", "content-security-policy": POLICY,
    "x-content-type-options": "nosniff", "referrer-policy": "strict-origin-when-cross-origin",
  } });
}

async function showPicture(req, env, name) {
  const range = req.headers.get("range");                               // videos are asked for in pieces
  const found = await stored(env, `pictures/${name}`, { headers: range ? { range } : {}, cf: { cacheEverything: true } });
  if (!found.ok) return new Response("Not found", { status: 404 });
  const headers = new Headers({
    "cache-control": "public, max-age=31536000, immutable", "x-content-type-options": "nosniff",
    "content-security-policy": "default-src 'none'; sandbox",
  });
  for (const name of ["content-type", "content-length", "content-range", "accept-ranges", "etag"]) {
    if (found.headers.has(name)) headers.set(name, found.headers.get(name));
  }
  return new Response(found.body, { status: found.status, headers });
}

// -------------------------------------------------------------- what shoppers do

async function shopAction(req, env, url, shop, action, reading) {
  if (reading && (action === "site" || action === "legal")) {
    const found = await stored(env, `${shop}/${action}.json`, fresh);
    return found.ok ? new Response(found.body, { headers: JSON_HEADERS }) : json({ detail: "This store is not open yet." }, 404);
  }
  if (!["GET", "POST"].includes(req.method)) return json({ detail: "Not Found" }, 404);
  const visitor = req.headers.get("cf-connecting-ip") ?? "";
  if (env.LIMITER && !(await env.LIMITER.limit({ key: visitor })).success) {
    return json({ detail: "That was a lot at once. Wait a minute and try again." }, 429);
  }
  if (Number(req.headers.get("content-length") ?? 0) > MOST_SENT) return json({ detail: "That is too much to send at once." }, 413);
  const done = await fetch(`${env.SUPABASE}/functions/v1/phone/shop/${shop}/${action}${url.search}`, {
    method: req.method,
    headers: { "content-type": "application/json", "x-shopper-ip": visitor, "x-store-token": req.headers.get("x-store-token") ?? "" },
    body: req.method === "POST" ? await req.text() : undefined,
  });
  return new Response(done.body, { status: done.status, headers: JSON_HEADERS });
}

/** A campaign link from a seller without a shop: opens a WhatsApp chat with the code typed. */
async function chatLink(req, env, token, code) {
  const got = await fetch(`${env.SUPABASE}/functions/v1/phone/shop/w/${token}/${code}`, {
    headers: { "x-shopper-ip": req.headers.get("cf-connecting-ip") ?? "" },
  });
  const { url } = got.ok ? await got.json() : {};
  return url?.startsWith("https://wa.me/") ? Response.redirect(url, 302) : page("This link is not valid", "Ask the shop to send it again.", 404);
}

// ------------------------------------------------------------------------ helpers

const JSON_HEADERS = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff" };
const json = (body, status = 200) => new Response(JSON.stringify(body), { status, headers: JSON_HEADERS });

/** A plain page in our own words. Never call it with anything a visitor typed. */
const page = (title, text, status = 200) => new Response(`<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>${title}</title><link rel="icon" href="/favicon.svg" type="image/svg+xml"><meta name="robots" content="noindex">
<style>:root{color-scheme:light dark}body{margin:0;min-height:100vh;display:grid;place-content:center;padding:24px;text-align:center;
font:17px/1.5 system-ui,sans-serif}h1{font-size:24px;margin:0 0 8px}p{margin:0;opacity:.7}</style></head>
<body><main><h1>${title}</h1><p>${text}</p></main></body></html>`, { status, headers: {
  "content-type": "text/html; charset=utf-8", "cache-control": "no-cache",
  "content-security-policy": "default-src 'none'; style-src 'unsafe-inline'; img-src 'self'", "x-content-type-options": "nosniff",
} });
