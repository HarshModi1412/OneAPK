"""
Bootstrap for running the backend Python modules on Android via Chaquopy.

Called once from OneTapApp.onCreate() with the app's filesDir path.
Patches environment so user_store, auth, and db all use local-file mode
pointed at Android's private storage.
"""
import os
import sys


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
