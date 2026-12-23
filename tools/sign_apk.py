"""Sign the APK from GitHub with the permanent key, on this computer.

    python tools/sign_apk.py                 newest OneTapManager-apk*.zip in Downloads
    python tools/sign_apk.py app.apk out.apk
    python tools/sign_apk.py --supabase https://abcd1234.supabase.co

--supabase connects the app to the accounts in that Supabase project. The address is
public. Never put a key in the app.

GitHub signs with a different temporary key each time, and Android only updates an
app when the key is the same. The key is in ../OneTapManager-signing, never in git.
Needs: pip install cryptography. Format: source.android.com, "APK Signature Scheme v2".
"""
import argparse
import hashlib
import io
import re
import struct
import zipfile
from pathlib import Path

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import padding
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat, pkcs12

MAGIC = b"APK Sig Block 42"
V2 = 0x7109871A
RSA_SHA256 = 0x0103
MB = 1 << 20


def block(data: bytes) -> bytes:
    return struct.pack("<I", len(data)) + data


def unblock(data: bytes) -> list[bytes]:
    parts = []
    while data:
        size = struct.unpack_from("<I", data)[0]
        parts.append(data[4:4 + size])
        data = data[4 + size:]
    return parts


def split(apk: bytes) -> tuple[bytes, bytes, bytes, bytes]:
    """The four parts of a signed APK: files, signing block, file list, end record."""
    end = apk.rindex(b"PK\5\6")
    listing = struct.unpack_from("<I", apk, end + 16)[0]
    if apk[listing - 16:listing] != MAGIC:
        raise SystemExit("This APK has no signature yet. Use the one GitHub built.")
    start = listing - 8 - struct.unpack_from("<Q", apk, listing - 24)[0]
    return apk[:start], apk[start:listing], apk[listing:end], apk[end:]


def digest(files: bytes, listing: bytes, end: bytes) -> bytes:
    """What gets signed. The end record counts as if the file list came right after the files."""
    end = end[:16] + struct.pack("<I", len(files)) + end[20:]
    chunks = [part[i:i + MB] for part in (files, listing, end) for i in range(0, len(part), MB)]
    sums = [hashlib.sha256(b"\xa5" + struct.pack("<I", len(c)) + c).digest() for c in chunks]
    return hashlib.sha256(b"\x5a" + struct.pack("<I", len(sums)) + b"".join(sums)).digest()


def signed_digest(signing_block: bytes) -> bytes:
    """The digest that the signature already in the APK vouches for."""
    pairs = signing_block[8:-24]
    while pairs:
        size, kind = struct.unpack_from("<QI", pairs)
        if kind == V2:
            signer = unblock(unblock(pairs[12:8 + size])[0])[0]
            for one in unblock(unblock(unblock(signer)[0])[0]):
                if struct.unpack_from("<I", one)[0] == RSA_SHA256:
                    return unblock(one[4:])[0]
        pairs = pairs[8 + size:]
    raise SystemExit("This APK is not signed in the expected way.")


def with_address(files: bytes, listing: bytes, end: bytes, address: str) -> tuple[bytes, bytes, bytes]:
    """The same parts with assets/supabase.txt added. PhoneServer.kt reads it."""
    apk = io.BytesIO(files + listing + end[:16] + struct.pack("<I", len(files)) + end[20:])
    with zipfile.ZipFile(apk, "a") as z:
        # Compressed, because Android wants uncompressed files lined up in a special way.
        z.writestr(zipfile.ZipInfo("assets/supabase.txt"), address, zipfile.ZIP_DEFLATED)
    data = apk.getvalue()
    end_at = data.rindex(b"PK\5\6")
    listing_at = struct.unpack_from("<I", data, end_at + 16)[0]
    return data[:listing_at], data[listing_at:end_at], data[end_at:]


def sign(apk: bytes, key, cert, address: str = "") -> bytes:
    files, old, listing, end = split(apk)
    summed = digest(files, listing, end)
    if summed != signed_digest(old):
        raise SystemExit("This APK is damaged or was changed after it was built. Download it again.")
    if address:
        files, listing, end = with_address(files, listing, end, address)
        summed = digest(files, listing, end)
    algorithm = struct.pack("<I", RSA_SHA256)
    data = block(block(algorithm + block(summed))) + block(block(cert.public_bytes(Encoding.DER))) + block(b"")
    signature = key.sign(data, padding.PKCS1v15(), hashes.SHA256())
    public = key.public_key().public_bytes(Encoding.DER, PublicFormat.SubjectPublicKeyInfo)
    signer = block(data) + block(block(algorithm + block(signature))) + block(public)
    value = block(block(signer))
    pair = struct.pack("<QI", len(value) + 4, V2) + value
    size = struct.pack("<Q", len(pair) + 24)
    new = size + pair + size + MAGIC
    return files + new + listing + end[:16] + struct.pack("<I", len(files) + len(new)) + end[20:]


def main() -> None:
    here = Path(__file__).resolve().parents[1]
    ask = argparse.ArgumentParser()
    ask.add_argument("apk", nargs="?", type=Path)
    ask.add_argument("out", nargs="?", type=Path)
    ask.add_argument("--key", type=Path, default=here.parent / "OneTapManager-signing")
    ask.add_argument("--supabase", default="", metavar="ADDRESS")
    args = ask.parse_args()
    address = args.supabase.strip().rstrip("/")
    if address and not re.fullmatch(r"https://[a-z0-9]{20}\.supabase\.co", address):
        raise SystemExit("--supabase must look like https://abcdefghijklmnopqrst.supabase.co")
    source = args.apk
    if source is None:
        found = sorted((Path.home() / "Downloads").glob("OneTapManager-apk*.zip"), key=lambda p: p.stat().st_mtime)
        if not found:
            raise SystemExit("No OneTapManager-apk.zip in Downloads. Download it from the GitHub run first.")
        source = found[-1]
    apk = source.read_bytes()
    if source.suffix == ".zip":
        apk = zipfile.ZipFile(io.BytesIO(apk)).read("app-debug.apk")
    password = (args.key / "password.txt").read_bytes().strip()
    key, cert, _ = pkcs12.load_key_and_certificates((args.key / "onetapmanager.p12").read_bytes(), password)
    out = args.out or source.with_name("OneTapManager.apk")
    out.write_bytes(sign(apk, key, cert, address))
    print(f"Signed: {out}\nFrom:   {source}\nKey:    {cert.fingerprint(hashes.SHA256()).hex()}")
    print(f"Accounts: {address or 'kept on the phone only'}")


if __name__ == "__main__":
    main()
