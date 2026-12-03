# FlowState Sync Service — Phase 1 backend

A tiny single-user sync server for the FlowState fork. Python 3 standard
library only (`http.server` + `sqlite3`) — no pip installs, nothing to
vendor. Storage is one SQLite file; each entity is stored verbatim as JSON
keyed by `(entityType, syncId)`, so fields the app adds later are never lost.

Design source: `~/workspace/goals/flowstate-live-sync-v2-fork/files/FLOWSTATE-SYNC-DESIGN.md`

## Run it

```bash
# 1. Set a token — generate one, never reuse the Hermes API key:
python3 -c "import secrets; print(secrets.token_urlsafe(32))"
export FLOWSTATE_SYNC_TOKEN='<paste generated token>'

# 2. Run (defaults: 127.0.0.1:8765, ./flowstate_sync.db)
python3 server.py
python3 server.py --host 0.0.0.0 --port 8765 --db /path/to/flowstate_sync.db
```

Token resolution order (first hit wins): env `FLOWSTATE_SYNC_TOKEN` →
env `FLOWSTATE_SYNC_TOKEN_FILE` → `--token-file` → env
`FLOWSTATE_SYNC_CONFIG` → `./config.json` (copy `config.example.json`).
The server **refuses to start without a real token** — there is no
unauthenticated mode. Never hardcode a token in source, never commit
`config.json` or the `.db` file (see `.gitignore`).

Other env knobs: `FLOWSTATE_SYNC_HOST`, `FLOWSTATE_SYNC_PORT`,
`FLOWSTATE_SYNC_DB`.

## Test it

```bash
python3 test_sync.py            # uses port 18765 + a throwaway DB
```

Starts the server, then checks health, auth (401s), push, pull,
upsert, last-write-wins, tombstones, and `habitNumericEntries`
identity. Prints PASS/FAIL per check; exit 0 only if all pass.
Current status: **17/17 PASS** (3 Dec 2026).

## API contract

All timestamps are epoch **milliseconds**. All sync fields added on top of
the app's `FlowStateExport` schema (`ExportSchema.kt`) are:

| field | type | meaning |
|---|---|---|
| `syncId` | string (UUID) | cross-device identity; primary key with entity type |
| `updatedAt` | int (epoch ms) | last write; drives last-write-wins and pull cursors |
| `deleted` | bool | tombstone — `true` means "deleted", entity is still returned by pull |

### `GET /health` — no auth

```json
200 {"status": "ok", "serverTime": 1764691200000}
```

### `POST /sync/push` — `Authorization: Bearer <token>`

Body: either `{"entities": { ... }}` or a bare `FlowStateExport`-shaped
object. Keys are the export list names: `tasks`, `subTasks`, `ideas`,
`checkLists`, `checkListItems`, `habits`, `habitEntries`,
`habitNumericEntries`, `categories`. Unknown keys → `400`.

```json
{
  "entities": {
    "categories": [
      {"syncId": "cat-1", "id": 1, "name": "General", "position": 0,
       "updatedAt": 1764691200000, "deleted": false}
    ],
    "tasks": [
      {"syncId": "9f1c…uuid", "id": 1, "title": "Buy milk", "description": "",
       "isDone": false, "position": 0, "priority": 1, "dueDate": null,
       "completedAt": null, "reminderTime": null, "categoryId": 1,
       "categorySyncId": "cat-1",
       "updatedAt": 1764691200000, "deleted": false}
    ],
    "habitNumericEntries": [
      {"habitId": 1, "habitSyncId": "habit-1", "epochDay": 20000, "value": 2.5,
       "updatedAt": 1764691200000, "deleted": false}
    ]
  }
}
```

Response (`207` instead of `200` if some entities were rejected, with
reasons in `errors`):

```json
200 {"accepted": 3, "skipped": 0,
     "perType": {"tasks": {"accepted": 1, "skipped": 0}, "...": {}},
     "errors": [], "serverTime": 1764691205000}
```

Semantics: upsert by `(type, syncId)`; an incoming entity wins iff
`incoming.updatedAt >= stored.updatedAt` (equal accepts, so retries are
idempotent), otherwise it counts as `skipped`. Delete = push the entity
with `deleted: true` and a newer `updatedAt` (tombstone, never a DELETE).

**syncId derivation fallbacks** (when the client sends no `syncId`):
`subTasks` / `checkListItems` use their `id` (already a String UUID in the
app); `habitEntries` use `"habitEntry:<id>"`; `habitNumericEntries` use
`"<habitSyncId|habitId>:<epochDay>"` (their Room PK is `(habitId, epochDay)`
— they have no `id`). All other types require an explicit `syncId`.

**Reference fields:** the app schema links rows with *local Int* ids
(`taskId`, `listId`, `habitId`, `categoryId`) which are meaningless on
another device. Clients should additionally send the matching `*SyncId`
field (`taskSyncId`, `listSyncId`, `habitSyncId`, `categorySyncId`) as
shown above; the server stores both verbatim and Phase 2 (Android) is
responsible for resolving `*SyncId` → local id on import. See "Design
mismatches" in the Phase 1 report.

### `GET /sync/pull?since=<epoch_ms>` — `Authorization: Bearer <token>`

Returns every entity with `updatedAt > since`, **including tombstones**,
grouped by type, plus the cursor to use next time:

```json
200 {"since": 0, "serverTime": 1764691205000,
     "tasks": [ ... ], "subTasks": [], "ideas": [], "checkLists": [],
     "checkListItems": [], "habits": [], "habitEntries": [],
     "habitNumericEntries": [], "categories": [ ... ]}
```

Client flow: store `serverTime`, pass it as `since` on the next pull.
First sync: `since=0`. Errors: `401` (missing/wrong token), `400`
(non-integer `since`).

### Entity field reference (mirrors `ExportSchema.kt` exactly)

- **tasks** — `id:Int, title, description, isDone:Bool, position:Int, priority:Int, dueDate:Long?, completedAt:Long?, reminderTime:Long?, categoryId:Int?`
- **subTasks** — `id:String(UUID), taskId:Int, title, description, isDone, priority, dueDate?, position, completedAt?, reminderTime?`
- **ideas** — `id:Int, title, content, createdAt:Long, color:Long, position, categoryId:Int?`
- **checkLists** — `id:Int, title, color:Long, position, categoryId:Int?`
- **checkListItems** — `id:String(UUID), listId:Int, text, isDone, position`
- **habits** — `id:Int, name, iconName, colorArgb:Int, createdAt:Long, habitType:String ("BOOLEAN"|"NUMERIC"), unit:String?, targetValue:Float?, step:Float, position, scheduledDays:String` (comma-joined day names; `ALL_DAYS` = all seven — in the Room entity this is a `Set<DayOfWeek>`, the export schema flattens it to a String)
- **habitEntries** — `id:Int, habitId:Int, completedAt:Long`
- **habitNumericEntries** — `habitId:Int, epochDay:Long, value:Float` (no `id`)
- **categories** — `id:Int, name, position`

## Deployment notes — Hermes VM (Phase 3, not done yet)

- Run it as its **own service on the Hermes VM**, next to Hermes — Hermes
  itself is agent/chat only and stores no tasks. Do **not** embed Hermes'
  `API_SERVER_KEY` anywhere in this service or the APK; this service has
  its own rotatable token (Settings in the app holds only this token).
- Expose it with Tailscale Serve on **its own port — e.g. `--https=8444` —
  never 443**. Port 443 is the Hermes API funnel; a bare
  `tailscale serve --bg <port>` silently replaces it (learned the hard way
  2026-11-14, Job Hunter Run 6).
  ```bash
  python3 server.py --host 127.0.0.1 --port 8766 --db ~/flowstate-sync/flowstate_sync.db
  tailscale serve --bg --https=8444 8766
  # app / Muse helper then use: https://hermes-vm.tail2b672b.ts.net:8444
  ```
- Keep the server bound to `127.0.0.1` and let Tailscale Serve be the only
  public face (tailnet-only). Put the token in the VM user's environment /
  a `config.json` with `chmod 600`, back up the `.db` with the Hermes VM
  backups, and run it under a supervisor (systemd user unit or tmux) so it
  restarts on reboot.
- Single-user, last-write-wins: fine for one person + Muse; not a
  multi-user design.

## Files

- `server.py` — the service (stdlib only)
- `test_sync.py` — end-to-end test (spins up its own server + temp DB)
- `config.example.json` — token config template (placeholder only)
