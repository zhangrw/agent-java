#!/usr/bin/env python3
"""Provision personal workbench tokens locally; only their hashes enter SQLite."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import secrets
import sqlite3

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("action", choices=["create", "rotate", "disable"])
parser.add_argument("username")
parser.add_argument("--data-dir", type=Path, default=Path(os.getenv("AGENT_DATA_DIR", ".agent-data")))
args = parser.parse_args()
if not re.fullmatch(r"[a-zA-Z0-9_-]{1,64}", args.username):
    parser.error("Invalid username")

os.umask(0o077)
args.data_dir.mkdir(parents=True, exist_ok=True)
schema = Path(__file__).resolve().parents[1] / "src/main/resources/db/sqlite/schema.sql"
token = secrets.token_urlsafe(32)
digest = hashlib.sha256(token.encode()).hexdigest()
with sqlite3.connect(args.data_dir / "workbench.sqlite") as db:
    db.executescript(schema.read_text())
    if args.action == "create":
        try:
            db.execute("INSERT INTO agent_account(username, token_digest) VALUES (?, ?)", (args.username, digest))
        except sqlite3.IntegrityError:
            parser.error("Account already exists")
    elif args.action == "rotate":
        changed = db.execute("UPDATE agent_account SET token_digest=?, enabled=1 WHERE username=?", (digest, args.username))
        if not changed.rowcount:
            parser.error("Unknown account")
    elif not db.execute("UPDATE agent_account SET enabled=0 WHERE username=?", (args.username,)).rowcount:
        parser.error("Unknown account")
if args.action != "disable":
    print(token)
