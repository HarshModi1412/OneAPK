# One Tap Manager for Android

The same One Tap Manager as the website: the same pages, the same styling
(`smart.css`, `ios.css`, `journey.css`) and the same backend, running on the phone.

## After changing the web app

```
python tools/sync_from_art.py
```

This copies the web app from `../Art` and checks that every file is identical.
To only check, add `--check`. Never edit `backend/` or `Smart CafeX/` in this
project; the next copy replaces them. If the shop designs changed, also publish
`shop-site` again (see its README).

## Building

Push to GitHub. The "Android app" workflow builds the APK, then opens it on an
emulator and checks that the real sign-in page appears with the iOS styling.
Download it from the run's **OneTapManager-apk** artifact.

To build on a computer: Java 17, Python 3.12 and the Android SDK, then
`./gradlew assembleDebug`.

### Signing

GitHub signs each APK with a temporary key. Before installing one, download it and run:

```
python tools/sign_apk.py
```

That writes `OneTapManager.apk` to Downloads, signed with the permanent key, so it
updates the installed app and keeps its data. The key is in
`D:\Claude\OneTapManager-signing`, not in git. Keep a backup: without it, installed
apps cannot be updated.

## Before you share the app

Fill in `PUBLIC_SETTINGS` in `app/src/main/python/phone_server.py` with the business
name, address and contacts from the website's Render dashboard. The legal pages use
them. Never put keys there.

## How it fits together

| Part | What it does |
|---|---|
| `app/src/main/python/backend`, `Smart CafeX`, `data` | The web app, copied exactly |
| `app/src/main/python/phone_server.py` | Runs it on the phone, only for this app |
| `app/requirements-android.txt` | Its libraries, at versions that exist for Android |
| `python/jiter.py` | Stands in for the one needed library with no Android build |
| `MainActivity.kt`, `web/` | The screen, file picker, camera, downloads, links |
| `python/phone_cloud.py`, `supabase/functions/phone` | Signs in and keeps data in Supabase |
| `python/phone_shop.py`, `shop-site` | Puts sellers' shops on the internet and brings orders back |
| `worker/` | Runs the website's scheduled job once a day, and looks for new orders every 15 minutes |
| `ui/`, `bridge/`, `data/` (Kotlin) | The earlier hand-written screens. No longer opened |

What needs the public website, and so cannot work from a phone alone, is listed in
`Art/docs/designs/android-exact-copy.md` under Limits.
