#!/usr/bin/env python3
"""
End-to-end test for the FlowState sync service.

Starts server.py on a local test port with a throwaway SQLite DB and a
test-only token, then checks: health, auth, push, pull, upsert,
last-write-wins conflict handling, tombstones, and the derived syncId
for habitNumericEntries. Prints PASS/FAIL per check and a summary;
exit code 0 only if every check passes.

Usage: python3 test_sync.py [--port 18765]
The token below is a test fixture for this local run only — it is not
used anywhere else and the server is killed when the test ends.
"""

import argparse
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
TEST_TOKEN = "test-token-for-local-test-run-only"
T0 = 1_700_000_000_000  # fixed base timestamp (epoch ms) for determinism

results = []


def check(name, ok, detail=""):
    results.append((name, ok))
    print(f"{'PASS' if ok else 'FAIL'}: {name}" + (f" — {detail}" if detail and not ok else ""))


def req(method, port, path, body=None, token=None, raw_headers=None):
    url = f"http://127.0.0.1:{port}{path}"
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(url, data=data, method=method)
    if data:
        r.add_header("Content-Type", "application/json")
    if token is not None:
        r.add_header("Authorization", f"Bearer {token}")
    if raw_headers:
        for k, v in raw_headers.items():
            r.add_header(k, v)
    try:
        with urllib.request.urlopen(r, timeout=10) as resp:
            return resp.status, json.loads(resp.read().decode() or "{}")
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read().decode() or "{}")
        except Exception:
            return e.code, {}


def sample_bundle(t):
    """One entity of (almost) every type, fields mirroring ExportSchema.kt."""
    return {
        "categories": [
            {"syncId": "cat-1", "id": 1, "name": "General", "position": 0,
             "updatedAt": t, "deleted": False}
        ],
        "tasks": [
            {"syncId": "task-1", "id": 1, "title": "Buy milk", "description": "",
             "isDone": False, "position": 0, "priority": 1, "dueDate": None,
             "completedAt": None, "reminderTime": None, "categoryId": 1,
             "categorySyncId": "cat-1", "updatedAt": t, "deleted": False}
        ],
        "subTasks": [
            # no syncId on purpose: id is already a String UUID in the app
            {"id": "sub-uuid-1", "taskId": 1, "taskSyncId": "task-1",
             "title": "Go to store", "description": "", "isDone": False,
             "priority": 0, "dueDate": None, "position": 0, "completedAt": None,
             "reminderTime": None, "updatedAt": t, "deleted": False}
        ],
        "ideas": [
            {"syncId": "idea-1", "id": 1, "title": "App idea", "content": "sync everything",
             "createdAt": t, "color": 12345, "position": 0, "categoryId": 1,
             "updatedAt": t, "deleted": False}
        ],
        "checkLists": [
            {"syncId": "list-1", "id": 1, "title": "Packing", "color": 0,
             "position": 0, "categoryId": 1, "updatedAt": t, "deleted": False}
        ],
        "checkListItems": [
            {"id": "item-uuid-1", "listId": 1, "listSyncId": "list-1",
             "text": "Passport", "isDone": False, "position": 0,
             "updatedAt": t, "deleted": False}
        ],
        "habits": [
            {"syncId": "habit-1", "id": 1, "name": "Read", "iconName": "book",
             "colorArgb": -10185078, "createdAt": t, "habitType": "BOOLEAN",
             "unit": None, "targetValue": None, "step": 1.0, "position": 0,
             "scheduledDays": "MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY,SATURDAY,SUNDAY",
             "updatedAt": t, "deleted": False}
        ],
        "habitEntries": [
            {"syncId": "habitEntry-1", "id": 1, "habitId": 1, "habitSyncId": "habit-1",
             "completedAt": t, "updatedAt": t, "deleted": False}
        ],
        "habitNumericEntries": [
            # no syncId / no id in the real schema: identity = habit + epochDay
            {"habitId": 1, "habitSyncId": "habit-1", "epochDay": 20000, "value": 2.5,
             "updatedAt": t, "deleted": False}
        ],
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=18765)
    args = parser.parse_args()
    port = args.port
    db_path = os.path.join(HERE, "test_sync.db")
    for suffix in ("", "-wal", "-shm"):
        if os.path.exists(db_path + suffix):
            os.remove(db_path + suffix)

    env = dict(os.environ, FLOWSTATE_SYNC_TOKEN=TEST_TOKEN)
    proc = subprocess.Popen(
        [sys.executable, os.path.join(HERE, "server.py"),
         "--host", "127.0.0.1", "--port", str(port), "--db", db_path],
        env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
    )
    try:
        # wait for health
        up = False
        for _ in range(50):
            try:
                status, _ = req("GET", port, "/health")
                if status == 200:
                    up = True
                    break
            except Exception:
                pass
            time.sleep(0.1)
        check("server starts and /health responds", up)
        if not up:
            print(proc.stdout.read() if proc.stdout else "")
            return 1

        status, body = req("GET", port, "/health")
        check("GET /health is unauthenticated and ok", status == 200 and body.get("status") == "ok")

        status, _ = req("GET", port, "/sync/pull?since=0")
        check("pull without token -> 401", status == 401)
        status, _ = req("GET", port, "/sync/pull?since=0", token="wrong-token")
        check("pull with wrong token -> 401", status == 401)
        status, _ = req("POST", port, "/sync/push", body=sample_bundle(T0))
        check("push without token -> 401", status == 401)

        status, body = req("POST", port, "/sync/push",
                           body={"entities": sample_bundle(T0)}, token=TEST_TOKEN)
        total = sum(len(v) for v in sample_bundle(T0).values())
        check("push sample bundle accepted", status in (200, 207) and body.get("accepted") == total,
              f"status={status} body={body}")

        status, body = req("GET", port, "/sync/pull?since=0", token=TEST_TOKEN)
        ok = (status == 200 and len(body.get("tasks", [])) == 1
              and body["tasks"][0]["title"] == "Buy milk"
              and len(body.get("habits", [])) == 1
              and len(body.get("habitNumericEntries", [])) == 1
              and body["habitNumericEntries"][0]["value"] == 2.5)
        check("pull since=0 returns pushed entities with real field names", ok, f"body={body}")

        status, body = req("GET", port, f"/sync/pull?since={T0}", token=TEST_TOKEN)
        empty = all(len(body.get(k, [])) == 0 for k in sample_bundle(T0).keys())
        check("pull since=T0 (nothing newer) returns empty lists", status == 200 and empty)

        # upsert with a newer updatedAt
        newer = {"tasks": [dict(sample_bundle(T0)["tasks"][0], title="Buy oat milk",
                                updatedAt=T0 + 1000)]}
        status, body = req("POST", port, "/sync/push", body={"entities": newer}, token=TEST_TOKEN)
        check("newer upsert accepted", status == 200 and body.get("accepted") == 1)
        status, body = req("GET", port, f"/sync/pull?since={T0}", token=TEST_TOKEN)
        check("pull after upsert shows new title",
              len(body.get("tasks", [])) == 1 and body["tasks"][0]["title"] == "Buy oat milk")

        # stale write must lose (last-write-wins)
        stale = {"tasks": [dict(sample_bundle(T0)["tasks"][0], title="STALE",
                                updatedAt=T0 + 500)]}
        status, body = req("POST", port, "/sync/push", body={"entities": stale}, token=TEST_TOKEN)
        check("stale push is skipped", status == 200 and body.get("skipped") == 1 and body.get("accepted") == 0,
              f"body={body}")
        status, body = req("GET", port, "/sync/pull?since=0", token=TEST_TOKEN)
        check("stale value did not overwrite stored entity",
              body["tasks"][0]["title"] == "Buy oat milk")

        # derived identity for habitNumericEntries: same habit+epochDay updates in place
        numeric = {"habitNumericEntries": [
            {"habitId": 1, "habitSyncId": "habit-1", "epochDay": 20000, "value": 3.5,
             "updatedAt": T0 + 2000, "deleted": False}]}
        req("POST", port, "/sync/push", body={"entities": numeric}, token=TEST_TOKEN)
        status, body = req("GET", port, "/sync/pull?since=0", token=TEST_TOKEN)
        entries = body.get("habitNumericEntries", [])
        check("habitNumericEntry upserts by (habit, epochDay), no duplicate",
              len(entries) == 1 and entries[0]["value"] == 3.5, f"entries={entries}")

        # tombstone
        tomb = {"tasks": [dict(sample_bundle(T0)["tasks"][0], updatedAt=T0 + 3000, deleted=True)]}
        status, body = req("POST", port, "/sync/push", body={"entities": tomb}, token=TEST_TOKEN)
        check("tombstone push accepted", status == 200 and body.get("accepted") == 1)
        status, body = req("GET", port, f"/sync/pull?since={T0 + 2000}", token=TEST_TOKEN)
        tasks = body.get("tasks", [])
        check("pull includes tombstone with deleted=true",
              len(tasks) == 1 and tasks[0].get("deleted") is True, f"tasks={tasks}")

        # unknown entity type rejected
        status, _ = req("POST", port, "/sync/push",
                        body={"entities": {"widgets": []}}, token=TEST_TOKEN)
        check("unknown entity type -> 400", status == 400)

        status, _ = req("GET", port, "/sync/pull?since=abc", token=TEST_TOKEN)
        check("non-integer since -> 400", status == 400)
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=5)
        except Exception:
            proc.kill()
        for suffix in ("", "-wal", "-shm"):
            if os.path.exists(db_path + suffix):
                os.remove(db_path + suffix)

    passed = sum(1 for _, ok in results if ok)
    print(f"\n{passed}/{len(results)} checks passed")
    print("RESULT: " + ("PASS" if passed == len(results) else "FAIL"))
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
