"""Copy the One Tap Manager web app into this Android project, byte for byte.

    python tools/sync_from_art.py             copy, then verify
    python tools/sync_from_art.py --check     verify only; exit 1 if anything differs
    python tools/sync_from_art.py --source D:/somewhere/Art

The copy keeps the web project's own folder layout, because backend/main.py finds
its pages relative to itself. What is copied is what a deploy would get: every
file git knows about in the two app folders, including edits not committed yet.

The shops' own styles and scripts are also copied to shop-site/public, which Cloudflare
serves. After changing those, publish shop-site again (see its README).

data/ is an allow-list on purpose. backend/main.py creates accounts from
data/user.csv when it finds one, so copying that file would put every seller's
email and password hash inside the app.
"""
import argparse
import hashlib
import shutil
import subprocess
import sys
from pathlib import Path

PROJECT = Path(__file__).resolve().parent.parent
DEST = PROJECT / "app" / "src" / "main" / "python"
APP_DIRS = ("backend", "Smart CafeX")
DATA_FILES = ("data/sample_transactions.csv",)
SITE = PROJECT / "shop-site" / "public"
SITE_FILES = {                    # in shop-site/public -> in the web app
    **{f"store-static/{n}": f"Smart CafeX/storefront/{n}"
       for n in ("store.css", "designs.css", "store.js", "designs.js")},
    "oops.js": "Smart CafeX/storefront/oops.js",
    "consent.js": "Smart CafeX/storefront/consent.js",
}


def source_files(source: Path) -> list[str]:
    out = subprocess.run(
        ["git", "-C", str(source), "ls-files", "-z", "-co", "--exclude-standard", "--", *APP_DIRS],
        check=True, capture_output=True).stdout.decode("utf-8")
    names = [n for n in out.split("\0") if n and (source / n).is_file()]
    missing = [n for n in ("backend/main.py", "Smart CafeX/smart.html", "Smart CafeX/ios.css",
                           *DATA_FILES) if not (source / n).is_file()]
    if missing:
        sys.exit(f"{source} does not look like the web app. Missing: {', '.join(missing)}")
    return sorted({*names, *DATA_FILES})


def copied_files() -> list[str]:
    return sorted(p.relative_to(DEST).as_posix()
                  for top in (*APP_DIRS, "data") for p in (DEST / top).rglob("*")
                  if p.is_file() and "__pycache__" not in p.parts)


def digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def differences(source: Path, names: list[str]) -> list[str]:
    here = set(copied_files())
    out = [f"extra    {n}" for n in sorted(here - set(names))]
    for n in names:
        if n not in here:
            out.append(f"missing  {n}")
        elif digest(source / n) != digest(DEST / n):
            out.append(f"differs  {n}")
    out += [f"differs  shop-site/public/{here}" for here, there in SITE_FILES.items()
            if not (SITE / here).is_file() or digest(SITE / here) != digest(source / there)]
    return out


def main() -> None:
    ap = argparse.ArgumentParser(description="Copy the web app into the Android project.")
    ap.add_argument("--check", action="store_true", help="only compare, change nothing")
    ap.add_argument("--source", type=Path, default=PROJECT.parent / "Art")
    args = ap.parse_args()

    names = source_files(args.source)
    if not args.check:
        for n in set(copied_files()) - set(names):
            (DEST / n).unlink()
        for n in names:
            (DEST / n).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(args.source / n, DEST / n)
        for here, there in SITE_FILES.items():
            (SITE / here).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(args.source / there, SITE / here)

    diff = differences(args.source, names)
    if diff:
        print("\n".join(diff))
        sys.exit(f"{len(diff)} file(s) not identical. Run: python tools/sync_from_art.py")
    print(f"Identical: {len(names)} files match {args.source}")


if __name__ == "__main__":
    main()
