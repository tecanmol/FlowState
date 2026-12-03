#!/usr/bin/env python3
"""
FlowState sync service — Phase 1 backend.

Python 3 standard library only (http.server + sqlite3). No dependencies.

Protocol (see README.md and ../.. design doc FLOWSTATE-SYNC-DESIGN.md):
  GET  /health                    unauthenticated liveness check
  POST /sync/push                 Bearer auth. Upsert by syncId,
                                  last-write-wins by updatedAt,
                                  tombstones via deleted=true.
  GET  /sync/pull?since=<ms>      Bearer auth. All entities with
                                  updatedAt > since, incl. tombstones.

Token resolution (first hit wins, NEVER hardcoded in source):
  1. env FLOWSTATE_SYNC_TOKEN
  2. env FLOWSTATE_SYNC_TOKEN_FILE  (file containing the token)
  3. env FLOWSTATE_SYNC_CONFIG      (JSON file with {"token": "..."})
  4. ./config.json next to this file (same shape)
If no token is configured the server refuses to start (except /health-only
is NOT offered as a fallback — an unauthenticated sync server is a bug).

Storage: one generic table, payload stored verbatim as JSON so the server
never loses a field the app adds later:
  entities(entity_type, sync_id, updated_at, deleted, payload)
  PRIMARY KEY (entity_type, sync_id)
"""

import argparse
import hmac
import json
import os
import sqlite3
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

# Entity type keys — exactly the FlowStateExport (ExportSchema.kt) list names.
ENTITY_TYPES = [
    "tasks",
    "subTasks",
    "ideas",
    "checkLists",
    "checkListItems",
    "habits",
    "habitEntries",
    "habitNumericEntries",
    "categories",
]

# Keys allowed at the top level of a push body besides entity types:
# a raw FlowStateExport-shaped body is accepted, so its metadata is ignored.
META_KEYS = {"schemaVersion", "exportTimestamp", "entities"}

_lock = threading.Lock()


def now_ms() -> int:
    return int(time.time() * 1000)


def derive_sync_id(entity_type: str, entity: dict):
    """Return a stable syncId for an entity, or None if it cannot be derived.

    Primary rule: the client sends `syncId` (UUID added in Room v22).
    Deterministic fallbacks for entity kinds whose export schema already
    carries a natural identity (verified in ExportSchema.kt):
      - subTasks / checkListItems: `id` is already a String UUID primary key
      - habitEntries: `id` is an Int, namespaced so it cannot collide with
        a UUID syncId from another client -> "habitEntry:<id>"
      - habitNumericEntries: no id at all; Room PK is (habitId, epochDay)
        -> "<habitSyncId|habitId>:<epochDay>"
    """
    sid = entity.get("syncId")
    if isinstance(sid, str) and sid:
        return sid
    if entity_type in ("subTasks", "checkListItems"):
        raw = entity.get("id")
        return str(raw) if raw is not None else None
    if entity_type == "habitEntries":
        raw = entity.get("id")
        return f"habitEntry:{raw}" if raw is not None else None
    if entity_type == "habitNumericEntries":
        habit_ref = entity.get("habitSyncId") or entity.get("habitId")
        epoch_day = entity.get("epochDay")
        if habit_ref is not None and epoch_day is not None:
            return f"{habit_ref}:{epoch_day}"
        return None
    return None


class Store:
    def __init__(self, db_path: str):
        self.db_path = db_path
        conn = self._connect()
        try:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS entities (
                    entity_type TEXT NOT NULL,
                    sync_id     TEXT NOT NULL,
                    updated_at  INTEGER NOT NULL,
                    deleted     INTEGER NOT NULL DEFAULT 0,
                    payload     TEXT NOT NULL,
                    PRIMARY KEY (entity_type, sync_id)
                )
                """
            )
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_entities_updated "
                "ON entities(updated_at)"
            )
            conn.commit()
        finally:
            conn.close()

    def _connect(self):
        conn = sqlite3.connect(self.db_path, timeout=30)
        conn.execute("PRAGMA journal_mode=WAL")
        return conn

    def push(self, bundle: dict):
        """Upsert a {entity_type: [entity, ...]} bundle. LWW by updatedAt.

        Returns (accepted, skipped, per_type_counts, errors).
        An incoming row wins when incoming.updatedAt >= stored.updatedAt
        (equal timestamps accept, so a same-ms retry is idempotent).
        """
        accepted = skipped = 0
        per_type = {}
        errors = []
        with _lock:
            conn = self._connect()
            try:
                for entity_type, items in bundle.items():
                    if not isinstance(items, list):
                        errors.append(f"{entity_type}: expected a list")
                        continue
                    a = s = 0
                    for entity in items:
                        if not isinstance(entity, dict):
                            errors.append(f"{entity_type}: entity is not an object")
                            s += 1
                            continue
                        sync_id = derive_sync_id(entity_type, entity)
                        if sync_id is None:
                            errors.append(
                                f"{entity_type}: missing syncId (and no derivable id)"
                            )
                            s += 1
                            continue
                        updated_at = entity.get("updatedAt")
                        if not isinstance(updated_at, (int, float)):
                            # Tolerate a missing clock: stamp with server time
                            # and surface it in the stored payload.
                            updated_at = now_ms()
                            entity["updatedAt"] = updated_at
                        updated_at = int(updated_at)
                        deleted = 1 if entity.get("deleted") else 0
                        entity["syncId"] = sync_id
                        entity["deleted"] = bool(deleted)
                        row = conn.execute(
                            "SELECT updated_at FROM entities "
                            "WHERE entity_type=? AND sync_id=?",
                            (entity_type, sync_id),
                        ).fetchone()
                        if row is not None and updated_at < row[0]:
                            s += 1  # stale write loses
                            continue
                        conn.execute(
                            "INSERT INTO entities(entity_type, sync_id, updated_at, deleted, payload) "
                            "VALUES (?,?,?,?,?) "
                            "ON CONFLICT(entity_type, sync_id) DO UPDATE SET "
                            "updated_at=excluded.updated_at, deleted=excluded.deleted, "
                            "payload=excluded.payload",
                            (
                                entity_type,
                                sync_id,
                                updated_at,
                                deleted,
                                json.dumps(entity, separators=(",", ":")),
                            ),
                        )
                        a += 1
                    per_type[entity_type] = {"accepted": a, "skipped": s}
                    accepted += a
                    skipped += s
                conn.commit()
            finally:
                conn.close()
        return accepted, skipped, per_type, errors

    def pull(self, since: int):
        result = {t: [] for t in ENTITY_TYPES}
        server_time = since
        conn = self._connect()
        try:
            rows = conn.execute(
                "SELECT entity_type, payload, updated_at FROM entities "
                "WHERE updated_at > ? ORDER BY updated_at ASC",
                (since,),
            ).fetchall()
        finally:
            conn.close()
        for entity_type, payload, updated_at in rows:
            try:
                entity = json.loads(payload)
            except json.JSONDecodeError:
                continue
            result.setdefault(entity_type, []).append(entity)
            server_time = max(server_time, int(updated_at))
        return result, server_time


def load_token(cli_token_file=None):
    env_token = os.environ.get("FLOWSTATE_SYNC_TOKEN")
    if env_token:
        return env_token.strip()
    token_file = cli_token_file or os.environ.get("FLOWSTATE_SYNC_TOKEN_FILE")
    if token_file and os.path.exists(token_file):
        with open(token_file, "r", encoding="utf-8") as fh:
            return fh.read().strip()
    config_path = os.environ.get("FLOWSTATE_SYNC_CONFIG") or os.path.join(
        os.path.dirname(os.path.abspath(__file__)), "config.json"
    )
    if config_path and os.path.exists(config_path):
        with open(config_path, "r", encoding="utf-8") as fh:
            cfg = json.load(fh)
        token = cfg.get("token")
        if token:
            return str(token).strip()
    return None


def make_handler(store: Store, token: str):
    class Handler(BaseHTTPRequestHandler):
        server_version = "FlowStateSync/1.0"
        protocol_version = "HTTP/1.1"

        # -- helpers -----------------------------------------------------
        def _send_json(self, status, obj):
            body = json.dumps(obj).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def _authorized(self):
            header = self.headers.get("Authorization", "")
            if not header.startswith("Bearer "):
                return False
            presented = header[len("Bearer "):].strip()
            return hmac.compare_digest(presented, token)

        def _require_auth(self):
            if self._authorized():
                return True
            self._send_json(401, {"error": "unauthorized"})
            return False

        def log_message(self, fmt, *args):  # keep stdout quiet-ish
            sys.stderr.write("%s - %s\n" % (self.address_string(), fmt % args))

        # -- routes ------------------------------------------------------
        def do_GET(self):
            parsed = urlparse(self.path)
            if parsed.path == "/health":
                self._send_json(200, {"status": "ok", "serverTime": now_ms()})
                return
            if parsed.path == "/sync/pull":
                if not self._require_auth():
                    return
                qs = parse_qs(parsed.query)
                raw_since = qs.get("since", ["0"])[0]
                try:
                    since = int(raw_since)
                except (TypeError, ValueError):
                    self._send_json(400, {"error": "since must be epoch milliseconds (integer)"})
                    return
                entities, server_time = store.pull(since)
                body = {"since": since, "serverTime": server_time}
                body.update(entities)
                self._send_json(200, body)
                return
            self._send_json(404, {"error": "not found"})

        def do_POST(self):
            parsed = urlparse(self.path)
            if parsed.path != "/sync/push":
                self._send_json(404, {"error": "not found"})
                return
            if not self._require_auth():
                return
            length = int(self.headers.get("Content-Length") or 0)
            raw = self.rfile.read(length) if length else b""
            try:
                data = json.loads(raw.decode("utf-8")) if raw else {}
            except (ValueError, UnicodeDecodeError):
                self._send_json(400, {"error": "body must be valid JSON"})
                return
            if not isinstance(data, dict):
                self._send_json(400, {"error": "body must be a JSON object"})
                return
            # Two accepted shapes:
            #  1. {"entities": {"tasks": [...], ...}}
            #  2. FlowStateExport-shaped: {"tasks": [...], "habits": [...], ...}
            bundle = data.get("entities") if isinstance(data.get("entities"), dict) else data
            unknown = [k for k in bundle.keys() if k not in ENTITY_TYPES and k not in META_KEYS]
            if unknown:
                self._send_json(400, {"error": f"unknown entity types: {unknown}"})
                return
            bundle = {k: v for k, v in bundle.items() if k in ENTITY_TYPES}
            if not bundle:
                self._send_json(400, {"error": "no entity lists in body"})
                return
            accepted, skipped, per_type, errors = store.push(bundle)
            status = 200 if not errors else 207
            self._send_json(
                status,
                {
                    "accepted": accepted,
                    "skipped": skipped,
                    "perType": per_type,
                    "errors": errors,
                    "serverTime": now_ms(),
                },
            )

        def do_PUT(self):
            self._send_json(405, {"error": "method not allowed"})

        def do_DELETE(self):
            self._send_json(405, {"error": "method not allowed"})

    return Handler


def main():
    parser = argparse.ArgumentParser(description="FlowState sync service (Phase 1)")
    parser.add_argument("--host", default=os.environ.get("FLOWSTATE_SYNC_HOST", "127.0.0.1"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("FLOWSTATE_SYNC_PORT", "8765")))
    parser.add_argument("--db", default=os.environ.get("FLOWSTATE_SYNC_DB",
                        os.path.join(os.path.dirname(os.path.abspath(__file__)), "flowstate_sync.db")))
    parser.add_argument("--token-file", default=None,
                        help="file containing the Bearer token (alternative to env/config)")
    args = parser.parse_args()

    token = load_token(args.token_file)
    if not token or token == "CHANGE_ME_generate_a_random_token":
        print("ERROR: no sync token configured. Set FLOWSTATE_SYNC_TOKEN, "
              "or FLOWSTATE_SYNC_TOKEN_FILE, or create config.json from "
              "config.example.json with a real random token.", file=sys.stderr)
        return 2

    store = Store(args.db)
    server = ThreadingHTTPServer((args.host, args.port), make_handler(store, token))
    print(f"FlowState sync listening on http://{args.host}:{args.port} (db: {args.db})")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
