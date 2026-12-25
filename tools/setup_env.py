"""Writes .env with random local passwords. Never overwrites an existing file."""
import secrets
from pathlib import Path

env = Path(__file__).resolve().parents[1] / ".env"
if env.exists():
    print(".env already exists, left as it is")
else:
    env.write_text(f"DB_PASSWORD={secrets.token_urlsafe(24)}\nGRAFANA_PASSWORD={secrets.token_urlsafe(24)}\n")
    print("Wrote .env")
