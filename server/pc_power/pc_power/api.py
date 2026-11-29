import json
import re
from urllib.parse import urlsplit

from fastapi import APIRouter, Depends, HTTPException, Request

from .config import ConfigurationError, PowerConfig
from .controller import PowerActionError, PowerController


_OPERATION_ID = re.compile(r"^[0-9a-f]{8}-[0-9a-f-]{27,40}$", re.IGNORECASE)


def require_session(request: Request):
    if not getattr(request.app.state, "auth_required", False) or not getattr(request.state, "session", None):
        raise HTTPException(401, detail={"code": "dashboard_session_required"})
    origin = request.headers.get("origin")
    if request.method != "GET" and origin and urlsplit(origin).netloc != request.url.netloc:
        raise HTTPException(403, detail={"code": "cross_origin_write"})


def create_router(config_factory=PowerConfig.from_environment, controller_factory=PowerController):
    router = APIRouter(dependencies=[Depends(require_session)])

    def configured_controller():
        try:
            config = config_factory()
            return config, controller_factory(config)
        except (ConfigurationError, ValueError, TypeError):
            raise HTTPException(503, detail={"code": "pc_power_not_configured"}) from None

    async def _read_operation_id(request: Request, *, require_confirm: bool, invalid_code: str) -> str:
        body = bytearray()
        async for chunk in request.stream():
            body.extend(chunk)
            if len(body) > 1024:
                raise HTTPException(413, detail={"code": "payload_too_large"})
        try:
            payload = json.loads(body)
            if not isinstance(payload, dict):
                raise ValueError()
            expected_keys = {"operation_id", "confirm"} if require_confirm else {"operation_id"}
            if set(payload) != expected_keys:
                raise ValueError()
            if require_confirm and payload["confirm"] is not True:
                raise ValueError()
            operation_id = payload["operation_id"]
            if not isinstance(operation_id, str) or not _OPERATION_ID.fullmatch(operation_id):
                raise ValueError()
        except (json.JSONDecodeError, KeyError, TypeError, ValueError):
            raise HTTPException(400, detail={"code": invalid_code}) from None
        return operation_id

    @router.get("/status")
    def status():
        config, controller = configured_controller()
        power_state = controller.status()
        health = controller.receiver_health()
        # An authenticated receiver proves reachability even when ICMP is blocked.
        if health.get("ready") is True or health.get("display_off_ready") is True:
            power_state = "awake"
        sleep_available = power_state == "awake" and health.get("ready") is True
        display_off_available = power_state == "awake" and health.get("display_off_ready") is True
        last_operation = health.get("last_operation")
        sleep_error = None
        if health.get("error") == "shutdown_privilege_missing":
            sleep_error = "shutdown_privilege_missing"
        elif isinstance(last_operation, dict) and last_operation.get("state") == "failed":
            sleep_error = "sleep_failed"
        last_display_off = health.get("last_display_off")
        display_off_error = None
        if health.get("display_off_error") == "display_privilege_missing":
            display_off_error = "display_privilege_missing"
        elif isinstance(last_display_off, dict) and last_display_off.get("state") == "failed":
            display_off_error = "display_off_failed"
        return {
            "api_version": 1,
            "target_name": config.target_name,
            "power_state": power_state,
            "wake_available": True,
            "sleep_available": sleep_available,
            "sleep_error": sleep_error,
            "display_off_available": display_off_available,
            "display_off_error": display_off_error,
        }

    @router.post("/wake", status_code=202)
    def wake():
        config, controller = configured_controller()
        try:
            state = controller.wake()
        except PowerActionError as error:
            raise HTTPException(502, detail={"code": error.code, "detail": error.detail}) from None
        return {"api_version": 1, "target_name": config.target_name, "result": state}

    @router.post("/sleep", status_code=202)
    async def sleep(request: Request):
        operation_id = await _read_operation_id(
            request, require_confirm=True, invalid_code="invalid_sleep_confirmation"
        )

        config, controller = configured_controller()
        try:
            state = controller.sleep(operation_id)
        except ConfigurationError:
            raise HTTPException(503, detail={"code": "sleep_receiver_not_configured"}) from None
        except PowerActionError as error:
            raise HTTPException(502, detail={"code": error.code, "detail": error.detail}) from None
        return {
            "api_version": 1,
            "target_name": config.target_name,
            "result": state,
            "operation_id": operation_id,
        }

    @router.post("/display-off", status_code=200)
    async def display_off(request: Request):
        operation_id = await _read_operation_id(
            request, require_confirm=False, invalid_code="invalid_display_off_request"
        )

        config, controller = configured_controller()
        try:
            state = controller.display_off(operation_id)
        except ConfigurationError:
            raise HTTPException(503, detail={"code": "sleep_receiver_not_configured"}) from None
        except PowerActionError as error:
            raise HTTPException(502, detail={"code": error.code, "detail": error.detail}) from None
        return {
            "api_version": 1,
            "target_name": config.target_name,
            "result": state,
            "operation_id": operation_id,
        }

    return router
