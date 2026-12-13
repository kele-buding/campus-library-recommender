import datetime
import http.client
import json
import os
import urllib.parse


MAX_CALLBACK_BYTES = 2 * 1024 * 1024


def handler(event, context):
    """FunctionGraph entry point for synchronous invocations and the daily timer."""
    if event.get("trigger_type") == "TIMER":
        result = remind("timer")
    elif event.get("op") == "purchase":
        result = purchase(event)
    elif event.get("op") == "remind" and event.get("source") == "manual":
        result = remind("manual")
    else:
        raise ValueError("Unsupported FunctionGraph event")
    return {"status": 200, "result": json.dumps(result)}


def purchase(event):
    values = {key: event.get(key) for key in ("book_id", "version", "available_count", "reservation_count")}
    if any(type(value) is not int or value < 0 for value in values.values()):
        raise ValueError("Invalid purchase snapshot")
    if not values["book_id"] or not values["version"]:
        raise ValueError("Invalid purchase book/version")
    return {
        "book_id": values["book_id"],
        "version": values["version"],
        "suggested_qty": max(0, values["reservation_count"] - values["available_count"]),
    }


def remind(source):
    snapshot = callback("GET", "/api/internal/reminders/candidates?source=" + source)
    today = datetime.date.fromisoformat(snapshot["today"])
    due_ids = [
        item["loan_id"]
        for item in snapshot["candidates"]
        if (datetime.date.fromisoformat(item["due_on"]) - today).days <= 3
    ]
    return callback("POST", "/api/internal/reminders/marks", {
        "today": snapshot["today"],
        "clock_version": snapshot["clock_version"],
        "due_loan_ids": due_ids,
    })


def callback(method, path, payload=None):
    base = urllib.parse.urlsplit(os.environ["REMINDER_CALLBACK_BASE_URL"])
    if base.scheme != "https" or not base.hostname or base.username is not None or base.query or base.fragment:
        raise ValueError("Reminder callback requires a configured HTTPS base URL")
    token = os.environ["CLOUD_CALLBACK_TOKEN"]
    if not token.strip() or token == "dev-callback-token-change-me":
        raise ValueError("Reminder callback requires a private token")
    headers = {"Accept": "application/json", "X-Reminder-Token": token}
    body = None
    if payload is not None:
        headers["Content-Type"] = "application/json"
        body = json.dumps(payload).encode("utf-8")
    connection = http.client.HTTPSConnection(base.hostname, base.port, timeout=4)
    try:
        connection.request(method, base.path.rstrip("/") + path, body=body, headers=headers)
        response = connection.getresponse()
        if response.status != 200:
            raise RuntimeError(f"Reminder callback rejected the request (HTTP {response.status})")
        data = response.read(MAX_CALLBACK_BYTES + 1)
        if len(data) > MAX_CALLBACK_BYTES:
            raise RuntimeError("Reminder callback response is too large")
        return json.loads(data)
    finally:
        connection.close()
