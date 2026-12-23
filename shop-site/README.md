# The shops' website

A free Cloudflare Worker that puts sellers' shops on the internet. The app draws each
shop's pages and stores them in Supabase; this shows them, and passes carts, orders and
sign-ins on to the Supabase function `phone`. How it all fits together:
`Art/docs/designs/shop-hosting.md`.

There is no secret in this folder, and none belongs here.

## Put it online

Once, on your computer: make a free account at dash.cloudflare.com, then in this folder

```
npm install
npx wrangler login
```

and press Allow in the page that opens. After that, and after every change here:

```
npx wrangler deploy
```

It prints the address, such as `https://shops.yourname.workers.dev`. The first time, save
that address in Supabase so the app knows where shops are (SQL editor):

```sql
insert into app_config (key, value) values ('shop_address', 'https://shops.yourname.workers.dev')
on conflict (key) do update set value = excluded.value;
```

Every published shop goes online the next time its seller opens the app.

## After changing the shop's look

`public/store-static`, `oops.js` and `consent.js` are copies from the web app. Never edit
them here: run `python tools/sync_from_art.py`, then `npx wrangler deploy`. Do this before
giving sellers a new APK, so new pages find their new styles.

## Try it here

`npx wrangler dev` shows the real shops at http://localhost:8787/<shop>.
