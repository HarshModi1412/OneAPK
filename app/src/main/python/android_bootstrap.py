"""
Bootstrap for running the backend Python modules on Android via Chaquopy.

Called once from OneTapApp.onCreate() with the app's filesDir path.
Patches environment so user_store, auth, and db all use local-file mode
pointed at Android's private storage. When Supabase credentials are
provided, cloud auth and sync are enabled.
"""
import os
import sys


def _patch_auth_helpers(auth):
    """Add mobile-friendly login/register wrappers to the auth module."""

    def verify_login(email: str, password: str) -> bool:
        """Check email+password against local user.csv or Supabase."""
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

    def get_user_plan(email: str) -> str:
        """Get the plan for a user."""
        try:
            return auth.get_plan(email)
        except Exception:
            return "free"

    auth.verify_login = verify_login
    auth.register_user = register_user
    auth.get_user_plan = get_user_plan


def init(files_dir: str, supabase_url: str = "", supabase_key: str = ""):
    os.environ["CAFEX_DATA_DIR"] = files_dir
    os.makedirs(os.path.join(files_dir, "user_data"), exist_ok=True)

    import backend.core.db as db

    if supabase_url and supabase_key:
        os.environ["SUPABASE_URL"] = supabase_url
        os.environ["SUPABASE_SECRET_KEY"] = supabase_key
        db._URL = supabase_url
        db._KEY = supabase_key
        db.SUPABASE_ENABLED = True
        db._client = None
    else:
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


def configure_supabase(url: str, key: str) -> bool:
    """Hot-configure Supabase after app start (from Account settings)."""
    try:
        import backend.core.db as db
        if url and key:
            os.environ["SUPABASE_URL"] = url
            os.environ["SUPABASE_SECRET_KEY"] = key
            db._URL = url
            db._KEY = key
            db.SUPABASE_ENABLED = True
            db._client = None
            return True
        return False
    except Exception:
        return False
