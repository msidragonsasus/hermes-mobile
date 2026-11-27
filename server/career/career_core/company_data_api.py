"""Dashboard API for the shared company data hub."""
import json

from fastapi import APIRouter, HTTPException, Request
from starlette.concurrency import run_in_threadpool

from .company_data import CompanyDataHub
from .store import CareerError


def create_data_router(store_factory):
    router = APIRouter(prefix="/companies/{company_id}/data")

    def call(callback):
        try:
            return callback(CompanyDataHub(store_factory()))
        except CareerError as error:
            raise HTTPException(error.status, {"code": error.code, "message": error.detail}) from None

    async def body(request):
        raw = bytearray()
        async for chunk in request.stream():
            if len(raw) + len(chunk) > 160000:
                raise HTTPException(413, {"code": "company_data_too_large"})
            raw.extend(chunk)
        try:
            value = json.loads(raw.decode("utf-8"))
            if isinstance(value, dict):
                return value
        except (ValueError, RecursionError):
            pass
        raise HTTPException(400, {"code": "invalid_company_data"})

    @router.get("")
    def list_items(company_id: str, query: str = "", offset: int = 0, limit: int = 30):
        return call(lambda hub: hub.list(company_id, query, offset, limit))

    @router.get("/{item_id}")
    def read_item(company_id: str, item_id: str):
        return call(lambda hub: hub.get(company_id, item_id))

    @router.post("")
    async def create_item(company_id: str, request: Request):
        payload = await body(request)
        return await run_in_threadpool(call, lambda hub: hub.create(company_id, payload))

    @router.post("/page-excerpts")
    async def save_excerpt(company_id: str, request: Request):
        payload = await body(request)
        return await run_in_threadpool(call, lambda hub: hub.create(company_id, payload, source="mypage"))

    @router.put("/{item_id}")
    async def update_item(company_id: str, item_id: str, request: Request):
        payload = await body(request)
        version = payload.pop("expected_version", None)
        return await run_in_threadpool(call, lambda hub: hub.change(company_id, item_id, version, payload=payload))

    @router.delete("/{item_id}")
    def delete_item(company_id: str, item_id: str, expected_version: int):
        return call(lambda hub: hub.change(company_id, item_id, expected_version))

    return router
