import json
import unittest
from unittest.mock import call, patch

import index


class FunctionGraphTest(unittest.TestCase):
    def test_legacy_example_token_never_opens_a_connection(self):
        with patch.dict("os.environ", {"CLOUD_CALLBACK_TOKEN": "dev-callback-token-change-me",
                                       "REMINDER_CALLBACK_BASE_URL": "https://example.invalid"}), \
                patch("index.http.client.HTTPSConnection") as connection:
            with self.assertRaises(ValueError):
                index.callback("GET", "/api/internal/reminders/candidates")
            connection.assert_not_called()

    def test_purchase_uses_snapshot_and_echoes_version(self):
        event = {"op": "purchase", "book_id": 115, "version": 1,
                 "available_count": 1, "reservation_count": 3}
        for version, available, reservations, expected in [
            (1, 1, 3, 2), (2, 0, 3, 3), (3, 1, 3, 2), (4, 1, 1, 0),
        ]:
            event.update(version=version, available_count=available, reservation_count=reservations)
            self.assertEqual(self.invoke(event),
                             {"book_id": 115, "version": version, "suggested_qty": expected})
        with self.assertRaises(ValueError):
            index.handler(dict(event, available_count=-1), None)

    def test_timer_and_manual_send_the_same_marks_from_the_business_date(self):
        snapshot = {"today": "2026-11-20", "clock_version": 3, "candidates": [
            {"loan_id": 2, "due_on": "2026-11-23"},
            {"loan_id": 5, "due_on": "2026-11-24"},
            {"loan_id": 9, "due_on": "2026-11-19"},
            {"loan_id": 10, "due_on": "2026-11-20"},
        ]}
        for source, event in [("timer", {"trigger_type": "TIMER"}),
                              ("manual", {"op": "remind", "source": "manual"})]:
            with patch("index.callback", side_effect=[snapshot, {"accepted_count": 3}]) as callback:
                self.assertEqual(self.invoke(event), {"accepted_count": 3})
                self.assertEqual(callback.call_args_list, [
                    call("GET", "/api/internal/reminders/candidates?source=" + source),
                    call("POST", "/api/internal/reminders/marks",
                         {"today": "2026-11-20", "clock_version": 3, "due_loan_ids": [2, 9, 10]}),
                ])

    def invoke(self, event):
        response = index.handler(event, None)
        self.assertEqual(response["status"], 200)
        return json.loads(response["result"])
