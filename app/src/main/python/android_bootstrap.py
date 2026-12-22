"""
Bootstrap for running the backend Python modules on Android via Chaquopy.

Called once from OneTapApp.onCreate() with the app's filesDir path.
Patches environment so user_store, auth, and db all use local-file mode
pointed at Android's private storage.
"""
import os
import sys


def _patch_auth_helpers(auth):
    """Add mobile-friendly login/register wrappers to the auth module."""

    def verify_login(email: str, password: str) -> bool:
        """Check email+password against local user.csv."""
        try:
            df, _ = auth._read_users_df()
            match = df[df["email"].astype(str).str.strip().str.lower() == email.strip().lower()]
            if match.empty:
                return False
            stored = str(match.iloc[0]["password"])
            return auth.verify_password(password, stored)
        except Exception:
            return False

    def register_user(email: str, password: str) -> bool:
        """Register a new local account. Returns True on success."""
        try:
            auth.register(email, password, plan="free")
            return True
        except (ValueError, Exception):
            return False

    auth.verify_login = verify_login
    auth.register_user = register_user


def init(files_dir: str):
    os.environ["CAFEX_DATA_DIR"] = files_dir
    os.makedirs(os.path.join(files_dir, "user_data"), exist_ok=True)

    import backend.core.db as db
    db.SUPABASE_ENABLED = False
    db._URL = ""
    db._KEY = ""

    import backend.core.auth as auth
    auth.BASE_DIR = files_dir
    auth._USERS_CSV = os.path.join(files_dir, "user.csv")

    import backend.core.user_store as user_store
    user_store._ROOT = os.path.join(files_dir, "user_data")
    os.makedirs(user_store._ROOT, exist_ok=True)

    _patch_auth_helpers(auth)
