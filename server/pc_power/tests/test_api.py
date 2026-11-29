import unittest
import uuid
from types import SimpleNamespace
from unittest import mock

from fastapi import FastAPI, Request
from fastapi.testclient import TestClient

from pc_power.api import create_router
from pc_power.controller import PowerActionError


class PowerStatusApiTests(unittest.TestCase):
    def client(self, controller):
        app = FastAPI()
        app.state.auth_required = True

        @app.middleware("http")
        async def test_session(request: Request, call_next):
            request.state.session = {"test": True}
            return await call_next(request)

        config = SimpleNamespace(target_name="test-desktop")
        app.include_router(create_router(lambda: config, lambda _: controller))
        return TestClient(app)

    def test_authenticated_receiver_enables_sleep_when_ping_is_blocked(self):
        controller = mock.Mock()
        controller.status.return_value = "asleep_or_unreachable"
        controller.receiver_health.return_value = {"ready": True, "display_off_ready": True}
        with self.client(controller) as client:
            result = client.get("/status")
        self.assertEqual(200, result.status_code)
        self.assertEqual("awake", result.json()["power_state"])
        self.assertTrue(result.json()["sleep_available"])
        self.assertTrue(result.json()["display_off_available"])

    def test_failure_and_missing_privilege_are_visible_without_exposing_native_details(self):
        controller = mock.Mock()
        controller.status.return_value = "awake"
        for health, expected, available, exp_disp_err, disp_avail in (
            (
                {"ready": False, "error": "shutdown_privilege_missing", "display_off_ready": False, "display_off_error": "display_privilege_missing"},
                "shutdown_privilege_missing",
                False,
                "display_privilege_missing",
                False,
            ),
            (
                {"ready": True, "last_operation": {"state": "failed", "native_error": 1314}, "display_off_ready": True, "last_display_off": {"state": "failed", "native_error": 5}},
                "sleep_failed",
                True,
                "display_off_failed",
                True,
            ),
            ({"ready": False}, None, False, None, False),
        ):
            controller.receiver_health.return_value = health
            with self.client(controller) as client:
                result = client.get("/status").json()
            self.assertEqual(expected, result["sleep_error"])
            self.assertEqual(available, result["sleep_available"])
            self.assertEqual(exp_disp_err, result["display_off_error"])
            self.assertEqual(disp_avail, result["display_off_available"])
            self.assertNotIn("native_error", result)

    def test_display_off_validates_payload_and_maps_controller_results(self):
        controller = mock.Mock()
        controller.display_off.return_value = "display_off_completed"
        operation_id = str(uuid.uuid4())
        with self.client(controller) as client:
            ok = client.post("/display-off", json={"operation_id": operation_id})
            self.assertEqual(200, ok.status_code)
            self.assertEqual("display_off_completed", ok.json()["result"])
            self.assertEqual(operation_id, ok.json()["operation_id"])
            controller.display_off.assert_called_once_with(operation_id)

            bad = client.post("/display-off", json={"operation_id": "bad"})
            self.assertEqual(400, bad.status_code)
            self.assertEqual("invalid_display_off_request", bad.json()["detail"]["code"])

            extra = client.post("/display-off", json={"operation_id": operation_id, "confirm": True})
            self.assertEqual(400, extra.status_code)

            controller.display_off.side_effect = PowerActionError("display_off_no_session", "none")
            err = client.post("/display-off", json={"operation_id": operation_id})
            self.assertEqual(502, err.status_code)
            self.assertEqual("display_off_no_session", err.json()["detail"]["code"])
